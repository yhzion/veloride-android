package inc.`fun`.joyride

/**
 * Shell command to Home for the end of a test. Android has done it when the command returns. The Home key is dealt with
 * later, and then it covered the app that the next test was just opening: Android waited for that one for ever.
 */
internal const val GO_HOME = "am start -a android.intent.action.MAIN -c android.intent.category.HOME"
