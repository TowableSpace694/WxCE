package com.hack.wxce.spoof

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo

class IdentityContext(
    base: Context,
    private val profile: WatchProfile.Device,
) : ContextWrapper(base) {

    val realPackageName: String = base.packageName

    private val spoofedAppInfo: ApplicationInfo by lazy {
        ApplicationInfo(base.applicationInfo).apply {
            packageName = WatchProfile.FAKE_PACKAGE
            processName = WatchProfile.FAKE_PACKAGE
        }
    }

    private val spoofedPm: android.content.pm.PackageManager by lazy {
        SpoofPackageManager(base.packageManager, this)
    }

    override fun getPackageName(): String = WatchProfile.FAKE_PACKAGE

    override fun getOpPackageName(): String = WatchProfile.FAKE_PACKAGE

    override fun getPackageManager(): android.content.pm.PackageManager = spoofedPm

    override fun getApplicationInfo(): ApplicationInfo = spoofedAppInfo

    override fun getApplicationContext(): Context = this

    override fun createPackageContext(packageName: String, flags: Int): Context =
        if (packageName == WatchProfile.FAKE_PACKAGE) this
        else super.createPackageContext(packageName, flags)

    override fun toString(): String =
        "IdentityContext(fake=${WatchProfile.FAKE_PACKAGE}, real=$realPackageName, device=${profile.brand}/${profile.model})"
}
