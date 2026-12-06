package com.hack.wxce.spoof

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.content.pm.InstallSourceInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import java.security.MessageDigest

@Suppress("DEPRECATION")
class SpoofPackageManager(
    private val real: PackageManager,
    private val ctx: IdentityContext,
) : PackageManager() {

    private fun isTargetPkg(pkg: String?): Boolean =
        pkg == WatchProfile.FAKE_PACKAGE || pkg == ctx.realPackageName

    @Volatile
    private var loggedOnce = false

    override fun getPackageInfo(packageName: String, flags: Int): PackageInfo =
        if (isTargetPkg(packageName)) spoofPackageInfo(flags.toLong())
        else real.getPackageInfo(packageName, flags)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun getPackageInfo(packageName: String, flags: PackageInfoFlags): PackageInfo =
        if (isTargetPkg(packageName)) spoofPackageInfo(flags.value)
        else real.getPackageInfo(packageName, flags)

    override fun getPackageInfo(
        versionedPackage: android.content.pm.VersionedPackage,
        flags: Int,
    ): PackageInfo =
        if (isTargetPkg(versionedPackage.packageName)) spoofPackageInfo(flags.toLong())
        else real.getPackageInfo(versionedPackage, flags)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun getPackageInfo(
        versionedPackage: android.content.pm.VersionedPackage,
        flags: PackageInfoFlags,
    ): PackageInfo =
        if (isTargetPkg(versionedPackage.packageName)) spoofPackageInfo(flags.value)
        else real.getPackageInfo(versionedPackage, flags)

    override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo =
        if (isTargetPkg(packageName)) spoofApplicationInfo(flags.toLong())
        else real.getApplicationInfo(packageName, flags)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun getApplicationInfo(packageName: String, flags: ApplicationInfoFlags): ApplicationInfo =
        if (isTargetPkg(packageName)) spoofApplicationInfo(flags.value)
        else real.getApplicationInfo(packageName, flags)

    override fun getPackageUid(packageName: String, flags: Int): Int =
        if (isTargetPkg(packageName)) Process.myUid()
        else real.getPackageUid(packageName, flags)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun getPackageUid(packageName: String, flags: PackageInfoFlags): Int =
        if (isTargetPkg(packageName)) Process.myUid()
        else real.getPackageUid(packageName, flags)

    @SuppressLint("NewApi")
    private fun spoofApplicationInfo(flags: Long, existingSrc: ApplicationInfo? = null): ApplicationInfo {
        val src = existingSrc ?: try {
            if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.TIRAMISU) {
                real.getApplicationInfo(ctx.realPackageName, ApplicationInfoFlags.of(flags))
            } else {
                real.getApplicationInfo(ctx.realPackageName, flags.toInt())
            }
        } catch (_: Throwable) {
            null
        }
        return ApplicationInfo(src ?: ctx.applicationInfo).apply {
            packageName = WatchProfile.FAKE_PACKAGE
            processName = WatchProfile.FAKE_PACKAGE
        }
    }

    @SuppressLint("NewApi")
    @Suppress("DEPRECATION")
    private fun spoofPackageInfo(flags: Long, existingSrc: PackageInfo? = null): PackageInfo {
        if (!loggedOnce) {
            loggedOnce = true
            android.util.Log.i(
                "SpoofPm",
                "served spoofed PackageInfo for ${WatchProfile.FAKE_PACKAGE} " +
                    "(sig=${SignatureStore.sha256Hex().take(16)}…, signingInfo=${SignatureStore.signingInfo != null})"
            )
        }
        val src = existingSrc ?: try {
            if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.TIRAMISU) {
                real.getPackageInfo(ctx.realPackageName, PackageInfoFlags.of(flags))
            } else {
                real.getPackageInfo(ctx.realPackageName, flags.toInt())
            }
        } catch (_: Throwable) {
            null
        }

        return (src ?: PackageInfo()).apply {
            packageName = WatchProfile.FAKE_PACKAGE
            versionName = WatchProfile.VERSION_NAME
            versionCode = WatchProfile.VERSION_CODE
            if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P) {
                longVersionCode = WatchProfile.VERSION_CODE.toLong()
            }
            applicationInfo = ApplicationInfo(
                src?.applicationInfo ?: ctx.baseContext.applicationInfo
            ).apply {
                packageName = WatchProfile.FAKE_PACKAGE
                processName = WatchProfile.FAKE_PACKAGE
            }
            signatures = SignatureStore.signatures
            if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P) {
                (SignatureStore.signingInfo as? SigningInfo)?.let {
                    signingInfo = it
                }
            }
            src?.let {
                firstInstallTime = it.firstInstallTime
                lastUpdateTime = it.lastUpdateTime
                sharedUserId = it.sharedUserId
            }
        }
    }

    private fun matchSpoofedCertificate(certificate: ByteArray, type: Int): Boolean {
        val sig = SignatureStore.signatures.firstOrNull() ?: return false
        return when (type) {
            CERT_INPUT_RAW_X509 -> sig.toByteArray().contentEquals(certificate)
            CERT_INPUT_SHA256 -> {
                val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                digest.contentEquals(certificate)
            }
            else -> false
        }
    }

    override fun currentToCanonicalPackageNames(p0: Array<String>) = real.currentToCanonicalPackageNames(p0)
    override fun canonicalToCurrentPackageNames(p0: Array<String>) = real.canonicalToCurrentPackageNames(p0)
    override fun getLaunchIntentForPackage(p0: String) = real.getLaunchIntentForPackage(p0)
    override fun getLeanbackLaunchIntentForPackage(p0: String) = real.getLeanbackLaunchIntentForPackage(p0)
    override fun getPackageGids(p0: String) = real.getPackageGids(p0)
    override fun getPackageGids(p0: String, p1: Int) = real.getPackageGids(p0, p1)
    override fun getPermissionInfo(p0: String, p1: Int) = real.getPermissionInfo(p0, p1)
    override fun queryPermissionsByGroup(p0: String?, p1: Int) = real.queryPermissionsByGroup(p0, p1)
    override fun getPermissionGroupInfo(p0: String, p1: Int) = real.getPermissionGroupInfo(p0, p1)
    override fun getAllPermissionGroups(p0: Int) = real.getAllPermissionGroups(p0)
    override fun getActivityInfo(p0: android.content.ComponentName, p1: Int) = real.getActivityInfo(p0, p1)
    override fun getReceiverInfo(p0: android.content.ComponentName, p1: Int) = real.getReceiverInfo(p0, p1)
    override fun getServiceInfo(p0: android.content.ComponentName, p1: Int) = real.getServiceInfo(p0, p1)
    override fun getProviderInfo(p0: android.content.ComponentName, p1: Int) = real.getProviderInfo(p0, p1)
    override fun getInstalledPackages(flags: Int): MutableList<PackageInfo> {
        val list = real.getInstalledPackages(flags)
        return list.map { info ->
            if (info.packageName == ctx.realPackageName) spoofPackageInfo(flags.toLong(), info) else info
        }.toMutableList()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun getInstalledPackages(flags: PackageInfoFlags): MutableList<PackageInfo> {
        val list = real.getInstalledPackages(flags)
        return list.map { info ->
            if (info.packageName == ctx.realPackageName) spoofPackageInfo(flags.value, info) else info
        }.toMutableList()
    }
    override fun getPackagesHoldingPermissions(p0: Array<String>, p1: Int) = real.getPackagesHoldingPermissions(p0, p1)
    override fun checkPermission(p0: String, p1: String) = real.checkPermission(p0, p1)
    override fun isPermissionRevokedByPolicy(p0: String, p1: String) = real.isPermissionRevokedByPolicy(p0, p1)
    override fun addPermission(p0: android.content.pm.PermissionInfo) = real.addPermission(p0)
    override fun addPermissionAsync(p0: android.content.pm.PermissionInfo) = real.addPermissionAsync(p0)
    override fun removePermission(p0: String) { real.removePermission(p0) }
    override fun checkSignatures(pkg1: String, pkg2: String): Int =
        if (isTargetPkg(pkg1) && isTargetPkg(pkg2)) SIGNATURE_MATCH
        else real.checkSignatures(pkg1, pkg2)

    override fun checkSignatures(uid1: Int, uid2: Int): Int =
        if (uid1 == Process.myUid() && uid2 == Process.myUid()) SIGNATURE_MATCH
        else real.checkSignatures(uid1, uid2)

    override fun hasSigningCertificate(packageName: String, certificate: ByteArray, type: Int): Boolean =
        if (isTargetPkg(packageName)) matchSpoofedCertificate(certificate, type)
        else if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P) real.hasSigningCertificate(packageName, certificate, type)
        else false

    override fun hasSigningCertificate(uid: Int, certificate: ByteArray, type: Int): Boolean =
        if (uid == Process.myUid()) matchSpoofedCertificate(certificate, type)
        else if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P) real.hasSigningCertificate(uid, certificate, type)
        else false

    override fun getPackagesForUid(uid: Int): Array<String>? =
        if (uid == Process.myUid()) arrayOf(WatchProfile.FAKE_PACKAGE)
        else real.getPackagesForUid(uid)

    override fun getNameForUid(uid: Int): String? =
        if (uid == Process.myUid()) WatchProfile.FAKE_PACKAGE
        else real.getNameForUid(uid)

    override fun getInstalledApplications(flags: Int): MutableList<ApplicationInfo> {
        val list = real.getInstalledApplications(flags)
        return list.map { info ->
            if (info.packageName == ctx.realPackageName) spoofApplicationInfo(flags.toLong(), info) else info
        }.toMutableList()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun getInstalledApplications(flags: ApplicationInfoFlags): MutableList<ApplicationInfo> {
        val list = real.getInstalledApplications(flags)
        return list.map { info ->
            if (info.packageName == ctx.realPackageName) spoofApplicationInfo(flags.value, info) else info
        }.toMutableList()
    }
    override fun isInstantApp() = real.isInstantApp()
    override fun isInstantApp(p0: String) = real.isInstantApp(p0)
    override fun getInstantAppCookieMaxBytes() = real.getInstantAppCookieMaxBytes()
    override fun getInstantAppCookie() = real.getInstantAppCookie()
    override fun clearInstantAppCookie() { real.clearInstantAppCookie() }
    override fun updateInstantAppCookie(p0: ByteArray?) { real.updateInstantAppCookie(p0) }
    override fun getSystemSharedLibraryNames() = real.getSystemSharedLibraryNames()
    override fun getSharedLibraries(p0: Int) = real.getSharedLibraries(p0)
    override fun getChangedPackages(p0: Int) = real.getChangedPackages(p0)
    override fun getSystemAvailableFeatures() = real.getSystemAvailableFeatures()
    override fun hasSystemFeature(p0: String) = real.hasSystemFeature(p0)
    override fun hasSystemFeature(p0: String, p1: Int) = real.hasSystemFeature(p0, p1)
    override fun resolveActivity(p0: android.content.Intent, p1: Int) = real.resolveActivity(p0, p1)
    override fun queryIntentActivities(p0: android.content.Intent, p1: Int) = real.queryIntentActivities(p0, p1)
    override fun queryIntentActivityOptions(p0: android.content.ComponentName?, p1: Array<android.content.Intent>?, p2: android.content.Intent, p3: Int) = real.queryIntentActivityOptions(p0, p1, p2, p3)
    override fun queryBroadcastReceivers(p0: android.content.Intent, p1: Int) = real.queryBroadcastReceivers(p0, p1)
    override fun resolveService(p0: android.content.Intent, p1: Int) = real.resolveService(p0, p1)
    override fun queryIntentServices(p0: android.content.Intent, p1: Int) = real.queryIntentServices(p0, p1)
    override fun queryIntentContentProviders(p0: android.content.Intent, p1: Int) = real.queryIntentContentProviders(p0, p1)
    override fun resolveContentProvider(p0: String, p1: Int) = real.resolveContentProvider(p0, p1)
    override fun queryContentProviders(p0: String?, p1: Int, p2: Int) = real.queryContentProviders(p0, p1, p2)
    override fun getInstrumentationInfo(p0: android.content.ComponentName, p1: Int) = real.getInstrumentationInfo(p0, p1)
    override fun queryInstrumentation(p0: String, p1: Int) = real.queryInstrumentation(p0, p1)
    override fun getDrawable(p0: String, p1: Int, p2: android.content.pm.ApplicationInfo?) = real.getDrawable(p0, p1, p2)
    override fun getActivityIcon(p0: android.content.ComponentName) = real.getActivityIcon(p0)
    override fun getActivityIcon(p0: android.content.Intent) = real.getActivityIcon(p0)
    override fun getActivityBanner(p0: android.content.ComponentName) = real.getActivityBanner(p0)
    override fun getActivityBanner(p0: android.content.Intent) = real.getActivityBanner(p0)
    override fun getDefaultActivityIcon() = real.getDefaultActivityIcon()
    override fun getApplicationIcon(p0: android.content.pm.ApplicationInfo) = real.getApplicationIcon(p0)
    override fun getApplicationIcon(p0: String) = real.getApplicationIcon(p0)
    override fun getApplicationBanner(p0: android.content.pm.ApplicationInfo) = real.getApplicationBanner(p0)
    override fun getApplicationBanner(p0: String) = real.getApplicationBanner(p0)
    override fun getActivityLogo(p0: android.content.ComponentName) = real.getActivityLogo(p0)
    override fun getActivityLogo(p0: android.content.Intent) = real.getActivityLogo(p0)
    override fun getApplicationLogo(p0: android.content.pm.ApplicationInfo) = real.getApplicationLogo(p0)
    override fun getApplicationLogo(p0: String) = real.getApplicationLogo(p0)
    override fun getUserBadgedIcon(p0: android.graphics.drawable.Drawable, p1: android.os.UserHandle) = real.getUserBadgedIcon(p0, p1)
    override fun getUserBadgedDrawableForDensity(p0: android.graphics.drawable.Drawable, p1: android.os.UserHandle, p2: android.graphics.Rect?, p3: Int) = real.getUserBadgedDrawableForDensity(p0, p1, p2, p3)
    override fun getUserBadgedLabel(p0: CharSequence, p1: android.os.UserHandle) = real.getUserBadgedLabel(p0, p1)
    override fun getText(p0: String, p1: Int, p2: android.content.pm.ApplicationInfo?) = real.getText(p0, p1, p2)
    override fun getXml(p0: String, p1: Int, p2: android.content.pm.ApplicationInfo?) = real.getXml(p0, p1, p2)
    override fun getApplicationLabel(info: ApplicationInfo): CharSequence =
        if (isTargetPkg(info.packageName)) "微信"
        else real.getApplicationLabel(info)
    override fun getResourcesForActivity(p0: android.content.ComponentName) = real.getResourcesForActivity(p0)
    override fun getResourcesForApplication(p0: android.content.pm.ApplicationInfo) = real.getResourcesForApplication(p0)
    override fun getResourcesForApplication(p0: String) = real.getResourcesForApplication(p0)
    override fun verifyPendingInstall(p0: Int, p1: Int) { real.verifyPendingInstall(p0, p1) }
    override fun extendVerificationTimeout(p0: Int, p1: Int, p2: Long) { real.extendVerificationTimeout(p0, p1, p2) }
    override fun setInstallerPackageName(p0: String, p1: String?) { real.setInstallerPackageName(p0, p1) }
    override fun getInstallerPackageName(packageName: String): String? =
        if (isTargetPkg(packageName)) null
        else real.getInstallerPackageName(packageName)

    @RequiresApi(Build.VERSION_CODES.R)
    override fun getInstallSourceInfo(packageName: String): InstallSourceInfo =
        if (isTargetPkg(packageName)) real.getInstallSourceInfo(ctx.realPackageName)
        else real.getInstallSourceInfo(packageName)
    override fun addPackageToPreferred(p0: String) { real.addPackageToPreferred(p0) }
    override fun removePackageFromPreferred(p0: String) { real.removePackageFromPreferred(p0) }
    override fun getPreferredPackages(p0: Int) = real.getPreferredPackages(p0)
    override fun addPreferredActivity(p0: android.content.IntentFilter, p1: Int, p2: Array<android.content.ComponentName>?, p3: android.content.ComponentName) { real.addPreferredActivity(p0, p1, p2, p3) }
    override fun clearPackagePreferredActivities(p0: String) { real.clearPackagePreferredActivities(p0) }
    override fun getPreferredActivities(p0: MutableList<android.content.IntentFilter>, p1: MutableList<android.content.ComponentName>, p2: String?) = real.getPreferredActivities(p0, p1, p2)
    override fun setComponentEnabledSetting(p0: android.content.ComponentName, p1: Int, p2: Int) { real.setComponentEnabledSetting(p0, p1, p2) }
    override fun getComponentEnabledSetting(p0: android.content.ComponentName) = real.getComponentEnabledSetting(p0)
    override fun setApplicationEnabledSetting(p0: String, p1: Int, p2: Int) { real.setApplicationEnabledSetting(p0, p1, p2) }
    override fun getApplicationEnabledSetting(p0: String) = real.getApplicationEnabledSetting(p0)
    override fun isSafeMode() = real.isSafeMode()
    override fun setApplicationCategoryHint(p0: String, p1: Int) { real.setApplicationCategoryHint(p0, p1) }
    override fun getPackageInstaller() = real.getPackageInstaller()
    override fun canRequestPackageInstalls() = real.canRequestPackageInstalls()
}
