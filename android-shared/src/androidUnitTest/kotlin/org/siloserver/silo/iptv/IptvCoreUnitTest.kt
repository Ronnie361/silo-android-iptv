package org.siloserver.silo.iptv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.iptv.db.IptvDatabase
import org.siloserver.silo.iptv.db.IptvProgramEntity
import org.siloserver.silo.iptv.epg.XmltvStreamParser
import org.siloserver.silo.iptv.repository.IptvRepository
import org.siloserver.silo.iptv.repository.XtreamVodStreamParser
import org.siloserver.silo.iptv.store.IptvSettingsStore
import org.siloserver.silo.iptv.sync.IptvCloudSyncClient
import org.siloserver.silo.iptv.sync.IptvCloudSyncStatus
import org.siloserver.silo.iptv.sync.IptvLanSyncClient
import org.siloserver.silo.iptv.sync.IptvLanSyncServer
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class IptvCoreUnitTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = IptvDatabase.createInMemory(context)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    @Test
    fun xmltvParserHandlesGzipAndFiltersChannelsAndWindow() = runTest {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <programme start="20261226060000 +0000" stop="20261226091500 +0000" channel="bbc1.uk">
                <title>Breakfast</title>
                <desc>Live news from Salford.</desc>
              </programme>
              <programme start="20261226060000 +0000" stop="20261226091500 +0000" channel="ignored.ch">
                <title>Ignored Channel Show</title>
              </programme>
              <programme start="20200101000000 +0000" stop="20200101010000 +0000" channel="bbc1.uk">
                <title>Ancient Show Outside Window</title>
              </programme>
            </tv>
        """.trimIndent()

        val gzBytes = ByteArrayOutputStream().use { bos ->
            GZIPOutputStream(bos).use { it.write(xml.toByteArray(Charsets.UTF_8)) }
            bos.toByteArray()
        }

        val winStart = IptvGuideTimeline.parseXmltvTimestamp("20261226000000 +0000")!!
        val winEnd = IptvGuideTimeline.parseXmltvTimestamp("20261227000000 +0000")!!
        val kept = mutableListOf<IptvProgramEntity>()

        val summary = XmltvStreamParser.parse(
            inputStream = ByteArrayInputStream(gzBytes),
            accountId = "acc1",
            allowedChannelIds = setOf("bbc1.uk"),
            windowStartMs = winStart,
            windowEndMs = winEnd,
        ) { batch -> kept.addAll(batch) }

        assertEquals(3, summary.parsedCount)
        assertEquals(1, summary.keptCount)
        assertEquals("Breakfast", kept.single().title)
        assertEquals("Live news from Salford.", kept.single().description)
    }

    @Test
    fun politeSyncRespectsRequestBudgetOnColdAndWarmStart() = runTest {
        val requestCount = AtomicInteger(0)
        val fixedNow = IptvGuideTimeline.parseXmltvTimestamp("20261226071500 +0000")!!

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount.incrementAndGet()
                val path = request.path.orEmpty()
                return when {
                    path.contains("action=get_live_categories") ->
                        MockResponse().setBody("""[{"category_id":"1","category_name":"UK | Entertainment"}]""")
                    path.contains("action=get_live_streams") ->
                        MockResponse().setBody(
                            """[{"num":101,"name":"BBC One HD","stream_id":101,"epg_channel_id":"bbc1.uk","category_id":"1","tv_archive":1,"tv_archive_duration":3}]""",
                        )
                    path.startsWith("/xmltv.php") ->
                        MockResponse().setBody(
                            """
                            <tv>
                              <programme start="20261226060000 +0000" stop="20261228120000 +0000" channel="bbc1.uk">
                                <title>Breakfast</title>
                                <desc>Morning news.</desc>
                              </programme>
                            </tv>
                            """.trimIndent(),
                        )
                    path.startsWith("/player_api.php") ->
                        MockResponse().setBody(
                            """{"user_info":{"auth":1,"status":"Active","active_cons":"1","max_connections":"2"},"server_info":{"timezone":"UTC"}}""",
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val repo = IptvRepository(
            context = context,
            db = db,
            credentialStore = InMemoryIptvCredentialStore(),
            settingsStore = IptvSettingsStore(context),
            clockMs = { fixedNow },
        )

        val added = repo.addXtreamAccount(
            name = "Home Provider",
            serverUrl = server.url("/").toString(),
            username = "silo_user",
            password = "secret",
        )
        assertTrue(added.isSuccess, "Expected addXtreamAccount success, got ${added.exceptionOrNull()}")
        // Cold start budget: accountInfo + categories + streams + xmltv = at most 4 requests
        assertEquals(4, requestCount.get())

        // Warm launch inside refresh window must make 0 provider requests
        repo.syncIfDue()
        assertEquals(4, requestCount.get())

        // Verify local guide queries work with 0 additional requests
        val channels = db.channelDao().getByAccount(added.getOrThrow().id)
        assertEquals(1, channels.size)
        val progs = repo.getProgramsForChannels(
            channels = listOf(
                IptvChannel(
                    accountId = channels[0].accountId,
                    channelKey = channels[0].channelKey,
                    streamId = channels[0].streamId,
                    number = channels[0].number,
                    name = channels[0].name,
                    categoryId = channels[0].categoryId,
                    epgChannelId = channels[0].epgChannelId,
                    hasArchive = channels[0].hasArchive,
                ),
            ),
            windowStartMs = fixedNow - 3_600_000L,
            windowEndMs = fixedNow + 6L * 3_600_000L,
        )
        assertEquals(1, progs.values.flatten().size)
        assertEquals(4, requestCount.get())
    }

    @Test
    fun siloAccountIdentitySurvivesSignOutAndIsolatesDifferentUsers() {
        val srv = ServerEntry(id = "local-1", url = "https://silo.example.com/", fetchedName = "Home Silo", verifiedServerId = "srv-uuid-42")
        val firstLogin = AccountEntry(localAccountId = "ephemeral-1", serverId = "local-1", serverUserId = "user-99", username = "Ronnie")
        val secondLoginAfterSignOut = AccountEntry(localAccountId = "ephemeral-2", serverId = "local-1", serverUserId = "user-99", username = "Ronnie")
        val otherUser = AccountEntry(localAccountId = "ephemeral-3", serverId = "local-1", serverUserId = "user-100", username = "Guest")

        val id1 = SiloIptvAccountScopeProvider.resolveIdentity(srv, firstLogin)
        val id2 = SiloIptvAccountScopeProvider.resolveIdentity(srv, secondLoginAfterSignOut)
        val idOther = SiloIptvAccountScopeProvider.resolveIdentity(srv, otherUser)

        assertEquals(id1.key, id2.key)
        assertEquals("Ronnie @ Home Silo", id1.displayLabel)
        assertTrue(id1.key != idOther.key)
    }

    @Test
    fun encryptedBackupRoundTripAndWrongPassphraseRejection() {
        val secretJson = """{"version":1,"accounts":[{"id":"a1","username":"u","password":"top-secret-password"}]}"""
        val encrypted = IptvBackupCrypto.encrypt(secretJson, "MyPass1234", iterations = 15_000)

        assertTrue(IptvBackupCrypto.isEncryptedEnvelope(encrypted))
        assertTrue(!encrypted.contains("top-secret-password"))

        val ok = IptvBackupCrypto.decrypt(encrypted, "MyPass1234")
        assertTrue(ok.isSuccess)
        assertEquals(secretJson, ok.getOrThrow())

        val bad = IptvBackupCrypto.decrypt(encrypted, "WrongPass")
        assertTrue(bad.isFailure)
    }

    @Test
    fun lanSyncServerAndClientTransferEncryptedCredentialsEndToEnd() = runTest {
        val received = mutableListOf<String>()
        val lanServer = IptvLanSyncServer(
            mode = IptvLanSyncServer.Mode.Receive,
            onEncryptedBackupReceived = { envelope, passphrase ->
                IptvBackupCrypto.decrypt(envelope, passphrase).map { plain ->
                    received.add(plain)
                    2
                }
            },
        )
        val url = lanServer.start(hostOverride = "127.0.0.1").getOrThrow()
        try {
            val payload = """{"version":1,"exportedAtMs":1000,"accounts":[{"id":"x1","name":"Omega","type":"XTREAM","serverUrl":"http://tv.example:8080","username":"alice","password":"pw"}]}"""
            val pushRes = IptvLanSyncClient.pushEncryptedBackupToTv(url, lanServer.pin, payload, iterations = 15_000)
            assertTrue(pushRes.isSuccess, "Expected LAN push success, got ${pushRes.exceptionOrNull()}")
            assertEquals(2, pushRes.getOrThrow())
            assertEquals(listOf(payload), received)

            val wrongPin = if (lanServer.pin == "000000") "111111" else "000000"
            val wrongPinRes = IptvLanSyncClient.pushEncryptedBackupToTv(url, wrongPin, payload, iterations = 15_000)
            assertTrue(wrongPinRes.isFailure, "Expected wrong PIN rejection")
        } finally {
            lanServer.stop()
        }
    }

    @Test
    fun optInIptvVodMakesZeroRequestsWhenDisabledAndSyncsMoviesAndSeriesWhenEnabled() = runTest {
        val vodRequests = AtomicInteger(0)
        val fixedNow = IptvGuideTimeline.parseXmltvTimestamp("20261226071500 +0000")!!

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.contains("get_vod") || path.contains("get_series")) {
                    vodRequests.incrementAndGet()
                }
                return when {
                    path.contains("action=get_live_categories") ->
                        MockResponse().setBody("""[{"category_id":"1","category_name":"UK"}]""")
                    path.contains("action=get_live_streams") ->
                        MockResponse().setBody("""[{"num":1,"name":"BBC One","stream_id":1,"category_id":"1"}]""")
                    path.contains("action=get_vod_categories") ->
                        MockResponse().setBody("""[{"category_id":"10","category_name":"Action Movies"}]""")
                    path.contains("action=get_vod_streams") ->
                        MockResponse().setBody("""[{"stream_id":501,"name":"Dune","category_id":"10","container_extension":"mkv","rating":"8.2"}]""")
                    path.contains("action=get_vod_info") ->
                        MockResponse().setBody("""{"info":{"plot":"Desert planet.","genre":"Sci-Fi","duration":"02:35:00"},"movie_data":{"container_extension":"mkv"}}""")
                    path.contains("action=get_series_categories") ->
                        MockResponse().setBody("""[{"category_id":"20","category_name":"Drama Series"}]""")
                    path.contains("action=get_series_info") ->
                        MockResponse().setBody("""{"info":{"plot":"Family drama."},"episodes":{"1":[{"id":"9001","episode_num":1,"title":"Pilot","container_extension":"mp4","season":1}]}}""")
                    path.contains("action=get_series") ->
                        MockResponse().setBody("""[{"series_id":77,"name":"Succession","category_id":"20","rating":"8.9"}]""")
                    path.startsWith("/xmltv.php") ->
                        MockResponse().setBody("""<tv></tv>""")
                    path.startsWith("/player_api.php") ->
                        MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active"},"server_info":{"timezone":"UTC"}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val settingsStore = IptvSettingsStore(context)
        settingsStore.setVodEnabled(false)
        val repo = IptvRepository(
            context = context,
            db = db,
            credentialStore = InMemoryIptvCredentialStore(),
            settingsStore = settingsStore,
            clockMs = { fixedNow },
        )

        val account = repo.addXtreamAccount(
            name = "Home Provider",
            serverUrl = server.url("/").toString(),
            username = "silo_user",
            password = "secret",
        ).getOrThrow()

        // Default OFF: syncVodIfDue must make 0 VOD/Series requests
        repo.syncVodIfDue(force = true)
        assertEquals(0, vodRequests.get())

        // Opt-in ON: syncs Movies + Series (4 requests: vod cats, vod streams, series cats, series list)
        settingsStore.setVodEnabled(true)
        assertTrue(repo.syncVodIfDue(force = true).isSuccess)
        assertEquals(4, vodRequests.get())

        val movies = repo.queryVodMovies(listOf(account.id), null, "", includeAdult = false)
        assertEquals(1, movies.size)
        assertEquals("Dune", movies[0].name)

        val movieDetails = repo.fetchVodMovieDetails(movies[0])
        assertEquals("Desert planet.", movieDetails.plot)
        val movieUrl = repo.resolveVodMovieStream(movies[0], movieDetails.containerExtension)!!.url
        assertTrue(movieUrl.endsWith("/movie/silo_user/secret/501.mkv"))

        val seriesList = repo.queryVodSeries(listOf(account.id), null, "", includeAdult = false)
        assertEquals(1, seriesList.size)
        val seriesDetails = repo.fetchVodSeriesDetails(seriesList[0]).getOrThrow()
        val ep = seriesDetails.episodesBySeason[1]!!.single()
        val epUrl = repo.resolveVodEpisodeStream(seriesList[0], ep)!!.url
        assertTrue(epUrl.endsWith("/series/silo_user/secret/9001.mp4"))

        // Resume progress saves and clears when completed (>= 94%)
        repo.saveVodProgress(account.id, movies[0].itemKey, 120_000L, 600_000L)
        assertEquals(120_000L, repo.getVodProgress(account.id, movies[0].itemKey)?.positionMs)
        repo.saveVodProgress(account.id, movies[0].itemKey, 580_000L, 600_000L)
        assertEquals(null, repo.getVodProgress(account.id, movies[0].itemKey))
    }

    @Test
    fun streamingVodParserHandlesGzipBomNestedFieldsAndBatches() = runTest {
        val rawMovies = "\uFEFF" + """
            [
              {"stream_id": 1, "name": "Movie One", "category_id": 10, "container_extension": "mkv", "stream_icon": "https://img/1.jpg", "rating": 7.5, "added": "1700000000", "category_ids": [10, 11], "extra": {"nested": true}},
              {"stream_id": null, "name": "Malformed Missing Id"},
              {"stream_id": "2", "name": "Movie Two", "category_id": "99", "container_extension": null, "rating": "0", "is_adult": "1"},
              {"stream_id": 3, "name": "Movie Three", "category_id": "10", "container_extension": "mp4"}
            ]
        """.trimIndent()
        val gzMovies = ByteArrayOutputStream().use { bos ->
            GZIPOutputStream(bos).use { it.write(rawMovies.toByteArray(Charsets.UTF_8)) }
            bos.toByteArray()
        }
        val batches = mutableListOf<Int>()
        val parsed = mutableListOf<String>()
        val summary = XtreamVodStreamParser.parseVodMovies(
            inputStream = ByteArrayInputStream(gzMovies),
            accountId = "acc1",
            adultCategoryIds = setOf("99"),
            batchSize = 2,
        ) { batch, _ ->
            batches.add(batch.size)
            parsed.addAll(batch.map { "${it.streamId}:${it.name}:${it.isAdult}" })
        }

        assertEquals(3, summary.totalParsed)
        assertEquals(listOf(2, 1), batches)
        assertEquals(
            listOf("1:Movie One:false", "2:Movie Two:true", "3:Movie Three:false"),
            parsed,
        )

        val rawSeries = """
            [
              {"series_id": 42, "name": "Dark", "category_id": "20", "backdrop_path": ["https://img/bg1.jpg", "https://img/bg2.jpg"], "plot": "Time loop.", "releaseDate": "2017-12-01", "rating": 8.7}
            ]
        """.trimIndent()
        val parsedSeries = mutableListOf<String>()
        XtreamVodStreamParser.parseSeries(
            inputStream = ByteArrayInputStream(rawSeries.toByteArray(Charsets.UTF_8)),
            accountId = "acc1",
            adultCategoryIds = emptySet(),
            batchSize = 2,
        ) { batch, _ ->
            parsedSeries.addAll(batch.map { "${it.seriesId}:${it.name}:${it.backdropUrl}" })
        }
        assertEquals(listOf("42:Dark:https://img/bg1.jpg"), parsedSeries)
    }

    @Test
    fun selfHostedCloudSyncEncryptsPushesAndRestoresOnSecondDevice() = runTest {
        val storedVault = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val storedRev = AtomicInteger(0)
        val seenAppKey = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val seenSiloServer = java.util.concurrent.atomic.AtomicReference<String?>(null)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path == "/worker/vault") {
                    seenAppKey.set(request.getHeader("X-App-Key"))
                    seenSiloServer.set(request.getHeader("X-Silo-Server"))
                    if (request.getHeader("X-App-Key") != "secret-app-key") {
                        return MockResponse().setResponseCode(403).setBody("""{"ok":false,"error":"invalid_app_key"}""")
                    }
                    if (request.getHeader("Authorization") != "Bearer silo-jwt-abc") {
                        return MockResponse().setResponseCode(401).setBody("""{"ok":false,"error":"invalid_silo_token"}""")
                    }
                    return when (request.method) {
                        "GET" -> {
                            val env = storedVault.get()
                            if (env == null) {
                                MockResponse().setResponseCode(404).setBody("""{"ok":false,"error":"vault_not_found"}""")
                            } else {
                                MockResponse().setBody("""{"ok":true,"revision":${storedRev.get()},"updatedAtMs":2000,"envelope":$env}""")
                            }
                        }
                        "PUT" -> {
                            val body = request.body.readUtf8()
                            assertTrue(!body.contains("super-secret-pw"), "Plaintext password must never leave device!")
                            val envVal = kotlinx.serialization.json.Json.parseToJsonElement(body)
                                .let { it as kotlinx.serialization.json.JsonObject }["envelope"].toString()
                            storedVault.set(envVal)
                            val rev = storedRev.incrementAndGet()
                            MockResponse().setBody("""{"ok":true,"revision":$rev,"updatedAtMs":2000}""")
                        }
                        "DELETE" -> {
                            storedVault.set(null)
                            MockResponse().setBody("""{"ok":true}""")
                        }
                        else -> MockResponse().setResponseCode(405)
                    }
                }
                return when {
                    path.contains("action=get_live_categories") ->
                        MockResponse().setBody("""[{"category_id":"1","category_name":"Sports"}]""")
                    path.contains("action=get_live_streams") ->
                        MockResponse().setBody("""[{"num":1,"name":"Sky Sports","stream_id":1,"category_id":"1"}]""")
                    path.startsWith("/xmltv.php") -> MockResponse().setBody("""<tv></tv>""")
                    path.startsWith("/player_api.php") ->
                        MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active"},"server_info":{"timezone":"UTC"}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val workerBaseUrl = "$baseUrl/worker"
        val identity = SiloAccountIdentity(
            key = "silo:srv-uuid-42|user:user-99",
            displayLabel = "Ronnie @ Home Silo",
            serverUrl = baseUrl,
        )
        val scopeProvider = SiloIptvAccountScopeProvider(null, fixedIdentity = identity)
        val settingsStore = IptvSettingsStore(context)
        settingsStore.setCloudSyncEnabled(true)
        settingsStore.setCloudSyncCustomUrl("")

        // Verify URL resolution priority: custom > baked-in Cloudflare Worker > silo server auto
        assertEquals(
            "https://custom.workers.dev/vault",
            IptvCloudSyncClient.resolveVaultUrl("https://silo.example", "https://baked.workers.dev", "https://custom.workers.dev"),
        )
        assertEquals(
            "https://baked.workers.dev/vault",
            IptvCloudSyncClient.resolveVaultUrl("https://silo.example", "https://baked.workers.dev", ""),
        )
        assertEquals(
            "https://silo.example/api/iptv-sync/vault",
            IptvCloudSyncClient.resolveVaultUrl("https://silo.example", "", ""),
        )

        // Device A adds an IPTV provider and pushes to baked-in Cloudflare Worker URL
        val credsA = InMemoryIptvCredentialStore()
        val repoA = IptvRepository(
            context = context,
            db = db,
            credentialStore = credsA,
            settingsStore = settingsStore,
            accountScopeProvider = scopeProvider,
        )
        val added = repoA.addXtreamAccount("Omega", baseUrl, "ronnie", "super-secret-pw").getOrThrow()
        val cloudA = IptvCloudSyncClient(
            repository = repoA,
            accountScopeProvider = scopeProvider,
            accessTokenProvider = { "silo-jwt-abc" },
            bakedDefaultUrl = workerBaseUrl,
            appKey = "secret-app-key",
            kdfIterations = 15_000,
        )
        assertTrue(cloudA.hasBakedDefaultUrl)
        assertTrue(cloudA.pushLocalChangesIfEnabled(manual = true).isSuccess)
        assertEquals(IptvCloudSyncStatus.SYNCED, cloudA.state.value.status)
        assertEquals(1L, cloudA.state.value.revision)
        assertEquals("secret-app-key", seenAppKey.get())
        assertEquals(baseUrl, seenSiloServer.get())

        // Device B (fresh empty Room DB + empty CredentialStore) signs into the SAME Silo account
        val dbB = IptvDatabase.createInMemory(context)
        try {
            val credsB = InMemoryIptvCredentialStore()
            val repoB = IptvRepository(
                context = context,
                db = dbB,
                credentialStore = credsB,
                settingsStore = settingsStore,
                accountScopeProvider = scopeProvider,
            )
            val cloudB = IptvCloudSyncClient(
                repository = repoB,
                accountScopeProvider = scopeProvider,
                accessTokenProvider = { "silo-jwt-abc" },
                bakedDefaultUrl = workerBaseUrl,
                appKey = "secret-app-key",
                kdfIterations = 15_000,
            )
            val pulled = cloudB.syncOnSignInOrLaunch(manual = false)
            assertTrue(pulled.isSuccess, "Expected Device B sync success, got ${pulled.exceptionOrNull()}")
            assertEquals(1, pulled.getOrThrow())
            val restoredAccounts = dbB.accountDao().getBySiloAccount(identity.key)
            assertEquals(1, restoredAccounts.size)
            assertEquals("Omega", restoredAccounts[0].name)
            assertEquals("super-secret-pw", credsB.getPassword(added.id))
        } finally {
            dbB.close()
        }
    }
}
