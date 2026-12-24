package com.opensab.app.ui.permissions

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.app.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PermissionRequestTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private var questions = 0
    private var answers = 0
    private var asked: List<Any?> = emptyList()
    private var opened: Intent? = null

    /** Android refusing without a question, which is all a rider sees of a permission it no longer asks about. */
    private val silentAndroid = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                if (contract is ActivityResultContracts.RequestMultiplePermissions) {
                    questions++
                    asked = (input as Array<*>).toList()
                    @Suppress("UNCHECKED_CAST")
                    dispatchResult(requestCode, (input as Array<String>).associateWith { false } as O)
                } else {
                    opened = input as Intent
                }
            }
        }
    }

    @Test
    fun aRefusalWithoutAQuestionIsExplainedFromTheFirstTapAndOnEveryOne() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides silentAndroid) {
                val ask = rememberPermissionRequest { answers++ }
                TextButton(onClick = { ask(PermissionId.SEND_SMS) }) { Text("Ask") }
            }
        }
        val help = context.getString(R.string.permission_help_app_info)

        for (tap in 1..2) {
            composeTestRule.onNodeWithText("Ask").performClick()
            composeTestRule.onNodeWithText(help).assertIsDisplayed()
            assertEquals(tap, questions)
            assertEquals(tap, answers)
            if (tap == 1) composeTestRule.onNodeWithText(context.getString(R.string.dialog_action_close)).performClick()
        }
        composeTestRule.onNodeWithText(context.getString(R.string.permission_help_open_app_info)).performClick()

        composeTestRule.onNodeWithText(help).assertDoesNotExist()
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened?.action)
        assertEquals("package:${context.packageName}", opened?.dataString)
    }

    /** As the setup assistant asks. */
    @Test
    fun severalAreAskedForWithOneQuestionAndExplainedOnce() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides silentAndroid) {
                val ask = rememberPermissionsRequest { answers++ }
                TextButton(onClick = { ask(listOf(PermissionId.CONTACTS, PermissionId.PLACE_CALLS)) }) { Text("Ask") }
            }
        }
        composeTestRule.onNodeWithText("Ask").performClick()

        composeTestRule.onNodeWithText(context.getString(R.string.permission_help_app_info)).assertIsDisplayed()
        assertEquals(1 to 1, questions to answers)
        assertEquals(listOf("android.permission.READ_CONTACTS", "android.permission.CALL_PHONE"), asked)
    }

    @Test
    fun theStepsForTheRestrictionAreOnlyThereWhenItMayBeIt() {
        val steps = context.getString(R.string.permission_help_restricted)
        composeTestRule.setContent {
            PermissionHelpDialog(PermissionId.NOTIFICATION_ACCESS, PermissionHelp.RESTRICTED, onOpenAppInfo = {}, onDismiss = {})
        }

        composeTestRule.onNodeWithText(steps).assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.permission_help_app_info)).assertDoesNotExist()
    }
}
