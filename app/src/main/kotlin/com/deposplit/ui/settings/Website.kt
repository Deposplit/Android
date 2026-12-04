package com.deposplit.ui.settings

/**
 * The pages on deposplit.com that Settings links to. Each URL serves both languages: the site
 * answers in whichever one the browser asks for, so the page opens in the phone's language.
 * iOS's `Website.swift` and phon's settings page link to the same four.
 */
object Website {
    const val SUPPORT = "https://www.deposplit.com/support"
    const val PRIVACY_POLICY = "https://www.deposplit.com/legalese/pp"
    const val TERMS_OF_SERVICE = "https://www.deposplit.com/legalese/tos"
    const val IMPRINT = "https://www.deposplit.com/legalese/imprint"
}
