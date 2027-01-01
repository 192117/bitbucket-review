import com.intellij.tools.ide.starter.product.pycharm.PyCharm
import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.getToolWindow
import com.intellij.driver.sdk.openToolWindow
import kotlin.time.Duration.Companion.seconds
import com.intellij.driver.sdk.waitFor
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.installer.ExistingIdeInstaller
import com.intellij.ide.starter.models.IdeInfo
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

@Remote("dev.bbreview.McpScenario", plugin = "dev.bbreview")
interface McpFixture {
    fun start()
    fun result(): String
}

class ReviewUiTest {
    @Test
    fun openReview(@TempDir project: Path) {
        project.resolve("demo.py").writeText("print('demo')\n")
        val sdk = Path.of(System.getProperty("review.ide"))
        val mcpFixture = System.getenv("BBREVIEW_MCP_FIXTURE")
        val ide = IdeInfo.PyCharm.copy(getInstaller = { ExistingIdeInstaller(if (sdk.fileName.toString() == "Contents") sdk.parent else sdk) })
        Starter.newContext(
            testName = "bitbucketReview",
            TestCase(ide, LocalProjectInfo(project))
        ).apply {
            pluginConfigurator.disablePlugins("com.intellij.air", "org.jetbrains.plugins.github", "org.jetbrains.plugins.gitlab")
            pluginConfigurator.installPluginFromPath(Path.of(System.getProperty("path.to.build.plugin")))
            if (mcpFixture != null) {
                Files.copy(Path.of(mcpFixture), paths.pluginsDir.resolve("BitbucketReview/lib/mcp-fixture.jar"))
            }
            applyVMOptionsPatch {
                addSystemProperty("user.home", System.getProperty("user.home"))
                addSystemProperty("idea.initially.ask.config", "never")
                addSystemProperty("ide.no.platform.update", true)
                for (protocol in listOf("http", "https")) {
                    addSystemProperty("$protocol.proxyHost", "127.0.0.1")
                    addSystemProperty("$protocol.proxyPort", 1)
                }
            }
        }.runIdeWithDriver(pauseOnIndicators = 90.seconds).useDriverAndCloseIde {
            val window = "Bitbucket Pull Requests"
            val stripe = ui.x("//div[@class='SquareStripeButton' and @accessiblename='$window']")
            val close = ui.x("//div[@accessiblename='Manage Subscriptions']//div[@accessiblename='Close']")
            val link = ui.x("//div[@class='JButton' and @accessiblename='Связать репозиторий…']")
            val checkConnection = ui.x("//div[@class='JButton' and @accessiblename='Проверить подключение']")
            waitFor("Bitbucket tool window registered", 90.seconds) { stripe.present() }

            // Project view can take the sidebar back during first-run initialization.
            // Send one click per activation, without relying on desktop pointer focus.
            var clicked = false
            waitFor("Bitbucket settings displayed", 90.seconds) {
                if (checkConnection.present()) return@waitFor true
                if (close.present()) {
                    close.postClick()
                    waitFor("Subscription dialog closed", 15.seconds) { close.notPresent() }
                    clicked = false
                } else if (stripe.present() && !getToolWindow(window).isVisible()) {
                    openToolWindow(window)
                    clicked = false
                } else if (!clicked && link.present() && link.isEnabled() && link.component.isShowing()) {
                    link.postClick()
                    clicked = true
                }
                false
            }
            if (mcpFixture != null) {
                ui.x("//div[@class='JButton' and @accessiblename='Cancel']").postClick()
                waitFor("Settings closed", 15.seconds) { checkConnection.notPresent() }
                val scenario = utility(McpFixture::class)
                scenario.start()
                for (action in listOf("Изменить черновик", "Удалить черновик", "Отмена")) {
                    val confirm = ui.x("//div[@class='JButton' and @accessiblename='$action']")
                    waitFor("IDE confirmation for $action", 90.seconds) {
                        check(scenario.result().isEmpty()) { "Missing confirmation: $action, ${scenario.result()}" }
                        confirm.present() && confirm.isEnabled() && confirm.component.isShowing()
                    }
                    confirm.postClick()
                }
                waitFor("Bitbucket MCP scenario completed", 45.seconds) { scenario.result().isNotEmpty() }
                check(scenario.result() == "ok") { scenario.result() }
            }
        }
    }
}
