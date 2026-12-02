package io.github.loopholetv.ui.parental

/** What the PIN screens say in English: literals, so the tests also pin the words themselves. */
internal const val TITLE_ENTER = "Enter PIN"
internal const val TITLE_CHOOSE = "Choose a PIN"
internal const val TITLE_AGAIN = "Type it again"
internal const val TITLE_CURRENT = "Enter your current PIN"
internal const val ERROR_MISMATCH = "PINs don't match"
internal const val ERROR_WRONG = "Wrong PIN"
internal fun waitText(seconds: Int) = "Too many tries. Try again in $seconds s"
internal const val FORGOT_LABEL = "Forgot PIN?"
internal const val CONFIRM_TITLE = "Remove all locks and the PIN?"
internal const val CONFIRM_BODY = "Locked channels will show to everyone."
