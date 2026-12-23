package com.ambient.android.contracts

interface ShellContract {
    fun isConnected(): Boolean
    fun launchOnDisplay(pkg: String, displayId: Int): Boolean
    fun tap(x: Int, y: Int, displayId: Int): Boolean
}
