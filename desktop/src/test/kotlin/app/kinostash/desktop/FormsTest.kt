package app.kinostash.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import app.kinostash.android.Core
import app.kinostash.android.data.StremioAccount
import app.kinostash.android.ui.KinostashTheme
import app.kinostash.android.ui.SettingsPage
import app.kinostash.android.ui.SettingsPageContent
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.net.InetSocketAddress

/** Enter sends a form, as its button does. (A phone's or a TV's own keyboard has ✓ for it, which is the same thing here.) */
@OptIn(ExperimentalTestApi::class)
class FormsTest {
    @get:Rule val rule = createComposeRule()
    private val asked = java.util.concurrent.CopyOnWriteArrayList<Pair<String, JSONObject>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.path; val sent = x.requestBody.readBytes().decodeToString()
            if (path.startsWith("/api/")) asked += path.removePrefix("/api/") to JSONObject(sent)
            val said = if (path == "/manifest.json") """{"id":"forms.test","name":"Forms test","version":"1.0.0","resources":["stream"],"types":["movie"],"catalogs":[]}"""
                else if (path == "/api/login") """{"result":{"authKey":"k"}}""" else """{"result":[]}"""
            x.sendResponseHeaders(200, said.length.toLong()); x.responseBody.use { it.write(said.toByteArray()) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @Before fun setUp() { StremioAccount.API = "$base/api"; Core.init(TestPlatform("forms")) }
    @After fun tearDown() { Core.account.logout(); StremioAccount.API = "https://api.strem.io/api"; server.stop(0) }

    private fun page(p: SettingsPage) = rule.setContent { KinostashTheme { Column(Modifier.verticalScroll(rememberScrollState())) { SettingsPageContent(p) } } }
    private fun field(name: String): SemanticsNodeInteraction = rule.onNode(hasSetTextAction() and (hasText(name) or hasAnyDescendant(hasText(name))))
    private fun SemanticsNodeInteraction.type(text: String) { performScrollTo(); requestFocus(); performTextInput(text) }
    private fun enter() { rule.onNode(isFocused()).performKeyInput { pressKey(Key.Enter) }; rule.waitForIdle() }

    @Test fun anAddonsLink() {
        page(SettingsPage.ADDONS)
        field("Addon link").type("$base/manifest.json"); enter()
        rule.until("the addon is there") { Core.addons.addons.value.any { it.id == "forms.test" } }
    }

    @Test fun signingIn() {
        page(SettingsPage.ACCOUNT)
        field("Email").type("me@example.com"); enter()
        field("Password").assertIsFocused()
        enter() // (nothing typed yet: as with the button, nothing happens)
        assertEquals(emptyList<String>(), asked.map { it.first })
        field("Password").type("secret"); enter()
        rule.until("signed in") { Core.account.isSignedIn }
        assertEquals("secret", asked.first { it.first == "login" }.second.getString("password"))
    }

    @Test fun aPersonsName() {
        page(SettingsPage.ACCOUNT)
        field("New person's name").type("Ada"); enter()
        rule.until("Ada is there") { Core.profiles.all.any { it.name == "Ada" } }
    }
}
