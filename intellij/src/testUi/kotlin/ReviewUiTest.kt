import com.intellij.tools.ide.starter.product.pycharm.PyCharm
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.openToolWindow
import kotlin.time.Duration.Companion.seconds
import com.intellij.driver.sdk.waitFor
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.installer.ExistingIdeInstaller
import com.intellij.ide.starter.models.IdeInfo
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.plugins.PluginConfigurator
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

class ReviewUiTest {
    @Test
    fun openReview(@TempDir project: Path) {
        project.resolve("demo.py").writeText("print('demo')\n")
        val sdk = Path.of(System.getProperty("review.ide"))
        val ide = IdeInfo.PyCharm.copy(getInstaller = { ExistingIdeInstaller(if (sdk.fileName.toString() == "Contents") sdk.parent else sdk) })
        Starter.newContext(
            testName = "bitbucketReview",
            TestCase(ide, LocalProjectInfo(project))
        ).apply {
            val plugins = PluginConfigurator(this)
            plugins.disablePlugins("com.intellij.air", "org.jetbrains.plugins.github", "org.jetbrains.plugins.gitlab")
            plugins.installPluginFromPath(Path.of(System.getProperty("path.to.build.plugin")))
            applyVMOptionsPatch {
                addSystemProperty("user.home", System.getProperty("user.home"))
                addSystemProperty("idea.initially.ask.config", "never")
                addSystemProperty("ide.no.platform.update", true)
                for (protocol in listOf("http", "https")) {
                    addSystemProperty("$protocol.proxyHost", "127.0.0.1")
                    addSystemProperty("$protocol.proxyPort", 1)
                }
            }
        }.runIdeWithDriver().useDriverAndCloseIde {
            waitFor("Bitbucket tool window registered", 90.seconds) {
                ui.x { byAccessibleName("Bitbucket Pull Requests") }.present()
            }
            val close = ui.x("//div[@accessiblename='Manage Subscriptions']//div[@accessiblename='Close']")
            if (close.present()) close.postClick()
            openToolWindow("Bitbucket Pull Requests")
            ui.x { byAccessibleName("Связать репозиторий…") }.postClick()
            waitFor("Bitbucket settings displayed", 45.seconds) {
                ui.x { byAccessibleName("Проверить подключение") }.present()
            }
        }
    }
}
