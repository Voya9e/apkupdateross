package com.apkupdateross

import com.apkupdateross.data.ui.CachedUpdateEntry
import com.apkupdateross.data.ui.GitHubSource
import com.apkupdateross.data.ui.Link
import com.apkupdateross.data.ui.ReleaseType
import com.apkupdateross.data.ui.restoreLink
import com.apkupdateross.data.ui.restoreSource
import com.apkupdateross.data.ui.Apk20Source
import com.apkupdateross.data.ui.AppUpdate
import com.apkupdateross.data.ui.CodebergSource
import com.apkupdateross.data.ui.DownloadChoice
import com.apkupdateross.data.ui.GitLabSource
import com.apkupdateross.data.ui.PlaySource
import com.apkupdateross.data.ui.SamsungGalaxyStoreSource
import com.apkupdateross.data.ui.Source
import com.apkupdateross.data.ui.UptodownSource
import com.apkupdateross.data.ui.matchRelease
import com.apkupdateross.data.ui.resolvedUrl
import com.apkupdateross.data.ui.toAppUpdate
import com.apkupdateross.data.ui.toCachedEntry
import com.apkupdateross.repository.UptodownRemoteVersion
import com.apkupdateross.repository.resolveUptodownDownload
import com.google.gson.Gson
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Test

class CachedUpdateEntryTest {

	@Test
	fun roundTripsLinksAndMetadata() {
		val gson = Gson()
		val urlEntry = CachedUpdateEntry(
			name = "Example",
			packageName = "com.example.app",
			version = "2.0.0-beta1",
			oldVersion = "1.0.0",
			versionCode = 200L,
			oldVersionCode = 100L,
			sourceName = GitHubSource.name,
			linkType = "URL",
			linkUrl = "https://example.com/app.apk",
			linkSize = 123456L,
			expectedPackageName = "com.example.app",
			sha256 = "abc",
			whatsNew = "Bug fixes",
			releaseTypeName = ReleaseType.Beta.name
		)
		val restoredEntry = gson.fromJson(gson.toJson(urlEntry), CachedUpdateEntry::class.java)
		assertEquals(GitHubSource, restoredEntry.restoreSource())
		assertEquals(
			Link.Url("https://example.com/app.apk", size = 123456L, expectedPackageName = "com.example.app", sha256 = "abc"),
			restoredEntry.restoreLink()
		)

		val splitEntry = urlEntry.copy(
			linkUrl = "https://4pda.to/forum/dl/post/1/app.zip.001",
			linkPartUrls = listOf(
				"https://4pda.to/forum/dl/post/1/app.zip.001",
				"https://4pda.to/forum/dl/post/2/app.zip.002"
			)
		)
		val restoredSplit = gson.fromJson(gson.toJson(splitEntry), CachedUpdateEntry::class.java)
		assertEquals(
			Link.Url(
				link = "https://4pda.to/forum/dl/post/1/app.zip.001",
				size = 123456L,
				expectedPackageName = "com.example.app",
				sha256 = "abc",
				partUrls = listOf(
					"https://4pda.to/forum/dl/post/1/app.zip.001",
					"https://4pda.to/forum/dl/post/2/app.zip.002"
				)
			),
			restoredSplit.restoreLink()
		)

		val xapkEntry = urlEntry.copy(linkType = "XAPK", linkUrl = "https://example.com/app.xapk", isXapk = true)
		assertEquals(Link.Xapk("https://example.com/app.xapk"), xapkEntry.restoreLink())

		val emptyEntry = urlEntry.copy(linkType = "EMPTY", linkUrl = "")
		assertEquals(Link.Empty, emptyEntry.restoreLink())
	}

	private fun update(source: Source, link: Link) = AppUpdate(
		"Example", "org.example.app", "2.0", "1.0", 20, 10, source,
		link = link, sourceUrl = "https://example.org/project", releaseUrl = "https://example.org/tag/2"
	)

	private fun roundTrip(app: AppUpdate): CachedUpdateEntry {
		val gson = Gson()
		val json = gson.toJson(app.toCachedEntry())
		for (secret in listOf("Authorization", "secret-token", "temporary", "requestHeaders", "Bearer")) {
			assertFalse(json.contains(secret))
		}
		return gson.fromJson(json, CachedUpdateEntry::class.java)
	}

	@Test
	fun uptodownRestoresFileIdentityWithoutPersistingTheResolvedUrl() = runBlocking {
		val cached = roundTrip(update(UptodownSource, Link.Url(
			"https://temporary", 123, sha256 = "abc", resolveUrl = { error("eager") },
			uptodownAppId = "42", uptodownFileId = "55"
		)))
		assertEquals("UPTODOWN", cached.linkType)
		assertEquals(Link.Empty, cached.toAppUpdate().link)
		val restored = cached.toAppUpdate(resolveUptodown = { entry ->
			resolveUptodownDownload(entry, emptyList(), 35, { error("lookup") }, { error("versions") }) { app, file ->
				"https://temporary/$app/$file"
			}
		})
		assertEquals("https://temporary/42/55", (restored.link as Link.Url).resolvedUrl())
		assertEquals(cached, roundTrip(restored))
	}

	@Test
	fun legacyUptodownOnlyResolvesTheDisplayedBuild() = runBlocking {
		val old = Gson().fromJson(
			"""{"sourceName":"Uptodown","packageName":"org.example.app","version":"2.0","versionCode":20,"linkSize":123,"linkType":"EMPTY"}""",
			CachedUpdateEntry::class.java
		)
		assertEquals(Link.Empty, old.toAppUpdate().link)
		val exact = UptodownRemoteVersion("55", "2.0", 20, 123, 24, emptyList(), "apk", "abc")
		val others = listOf(exact.copy(version = "3.0"), exact.copy(versionCode = 21),
			exact.copy(size = 124), exact.copy(minSdk = 36), exact.copy(arches = listOf("x86")))
		fun resolve(entry: CachedUpdateEntry, versions: List<UptodownRemoteVersion>) =
			resolveUptodownDownload(entry, listOf("arm64-v8a"), 35, { "42" }, { versions }) { a, f -> "$a/$f" }
		val restored = old.toAppUpdate(resolveUptodown = { resolve(it, others + exact) })
		assertEquals("42/55", (restored.link as Link.Url).resolvedUrl())
		assertThrows(IOException::class.java) { resolve(old, others) }
		assertThrows(IOException::class.java) { resolve(old.copy(sha256 = "other"), listOf(exact)) }
		Unit
	}

	@Test
	fun refreshesAuthenticatedAndDynamicRequestsOnlyOnDemand() = runBlocking {
		for (source in listOf(Apk20Source, SamsungGalaxyStoreSource, GitHubSource, GitLabSource, CodebergSource)) {
			val link = if (source == Apk20Source || source == SamsungGalaxyStoreSource) {
				Link.Url("https://temporary", 100, resolveUrl = { "fresh" })
			} else {
				Link.Url("https://temporary", 100, requestHeaders = mapOf("Authorization" to "Bearer secret-token"))
			}
			val app = update(source, link)
			val cached = roundTrip(app.copy(downloadChoices = listOf(DownloadChoice("alt", link))))
			assertEquals("REFRESH", cached.linkType)
			var calls = 0
			val fresh = link.copy(requestHeaders = mapOf("Authorization" to "rotated"))
			val restored = cached.toAppUpdate(refreshSource = { calls++; listOf(app.copy(link = fresh)) })
			assertEquals(0, calls)
			assertEquals(cached, roundTrip(restored))
			assertEquals(fresh, (restored.link as Link.Url).refresh!!())
			assertEquals(1, calls)
			val legacy = cached.copy(linkType = "EMPTY").toAppUpdate(refreshSource = { listOf(app) })
			assertEquals(link, (legacy.link as Link.Url).refresh!!())
		}
	}

	@Test
	fun playRestoresLazyDeliveryAndRejectsNewerVersions() = runBlocking {
		var deliveries = 0
		val app = update(PlaySource, Link.Play { deliveries++; emptyList() })
		val cached = roundTrip(app)
		assertEquals("PLAY", cached.linkType)
		val restored = cached.toAppUpdate(refreshSource = { listOf(app) })
		assertEquals(cached, roundTrip(restored))
		assertEquals(0, deliveries)
		(restored.link as Link.Play).getInstallFiles()
		val old = cached.copy(linkType = "EMPTY").toAppUpdate(refreshSource = { listOf(app.copy(versionCode = 21)) })
		assertThrows(IOException::class.java) { runBlocking { (old.link as Link.Play).getInstallFiles() } }
		assertEquals(1, deliveries)
	}

	@Test
	fun refusesMismatchedOrAmbiguousReleases() {
		val link = Link.Url("url", 123, sha256 = "abc", resolveUrl = { "fresh" })
		val app = update(SamsungGalaxyStoreSource, link)
		val cached = roundTrip(app)
		for (other in listOf(app.copy(version = "2.1"), app.copy(versionCode = 21), app.copy(packageName = "other"),
			app.copy(source = Apk20Source), app.copy(sourceUrl = "other"), app.copy(releaseUrl = "other"),
			app.copy(link = link.copy(size = 124)), app.copy(link = link.copy(sha256 = null)))) {
			assertThrows(IOException::class.java) { cached.matchRelease(listOf(other)) }
		}
		assertThrows(IOException::class.java) { cached.matchRelease(listOf(app, app)) }
		assertThrows(IOException::class.java) { cached.matchRelease(emptyList()) }
	}
}
