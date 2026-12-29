
package com.pluscubed.velociraptor.settings

import android.app.Activity
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.system.Os
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.parseAsHtml
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.oss.licenses.OssLicensesMenuActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pluscubed.velociraptor.BuildConfig
import com.pluscubed.velociraptor.R
import com.pluscubed.velociraptor.databinding.ActivitySettingsBinding
import com.pluscubed.velociraptor.limit.LimitService
import com.pluscubed.velociraptor.utils.PrefUtils
import com.pluscubed.velociraptor.utils.Utils
import kotlinx.coroutines.*
import java.io.File

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding

    companion object {
        const val PRIVACY_URL = "https://www.pluscubed.com/velociraptor/privacy_policy.html"
        const val TROUBLESHOOT_URL = "https://www.pluscubed.com/velociraptor/troubleshoot.html"

        private const val MENU_IMPORT_DATABASE = 9101
        private const val REQUEST_IMPORT_DATABASE = 9102
        private const val MENU_AGAMA_POSITION = 9103
        private const val MENU_TSR_DISPLAY = 9104
    }

    private val permissionsFragment = PermissionsFragment()
    private val providersFragment = ProvidersFragment()
    private val generalFragment = GeneralFragment()
    private val advancedFragment = AdvancedFragment()

    private var active: Fragment = permissionsFragment
    private var bottomNavigationSelectedItemId = R.id.action_permissions

    private var importingDatabase = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        supportFragmentManager.beginTransaction()
            .add(R.id.main_view, advancedFragment, "advanced")
            .hide(advancedFragment)
            .commit()

        supportFragmentManager.beginTransaction()
            .add(R.id.main_view, providersFragment, "providers")
            .hide(providersFragment)
            .commit()

        supportFragmentManager.beginTransaction()
            .add(R.id.main_view, generalFragment, "general")
            .hide(generalFragment)
            .commit()

        supportFragmentManager.beginTransaction()
            .add(R.id.main_view, permissionsFragment, "permissions")
            .commit()

        binding.bottomNavigation.setOnNavigationItemSelectedListener {
            when (it.itemId) {
                R.id.action_advanced -> {
                    supportFragmentManager.beginTransaction()
                        .hide(active)
                        .show(advancedFragment)
                        .commit()
                    active = advancedFragment
                    true
                }

                R.id.action_general -> {
                    supportFragmentManager.beginTransaction()
                        .hide(active)
                        .show(generalFragment)
                        .commit()
                    active = generalFragment
                    true
                }

                R.id.action_providers -> {
                    supportFragmentManager.beginTransaction()
                        .hide(active)
                        .show(providersFragment)
                        .commit()
                    active = providersFragment
                    true
                }

                R.id.action_permissions -> {
                    supportFragmentManager.beginTransaction()
                        .hide(active)
                        .show(permissionsFragment)
                        .commit()
                    active = permissionsFragment
                    true
                }

                else -> false
            }
        }

        if (BuildConfig.VERSION_CODE > PrefUtils.getVersionCode(this)
            && !PrefUtils.isFirstRun(this)
            && PrefUtils.isTermsAccepted(this)
        ) {
            showChangelog()
        }

        if (!PrefUtils.isTermsAccepted(this)) {
            showTermsDialog()
        }

        PrefUtils.setFirstRun(this, false)
        PrefUtils.setVersionCode(this, BuildConfig.VERSION_CODE)

        if (savedInstanceState != null) {
            bottomNavigationSelectedItemId = savedInstanceState.getInt(
                "selectedItemId",
                R.id.action_advanced
            )

            binding.bottomNavigation.selectedItemId =
                bottomNavigationSelectedItemId
        }
    }

    override fun onPause() {
        super.onPause()
        startLimitService(false)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_settings, menu)

        menu.add(
            Menu.NONE,
            MENU_IMPORT_DATABASE,
            Menu.NONE,
            "Import offline database"
        ).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)

        menu.add(Menu.NONE, MENU_AGAMA_POSITION, Menu.NONE, R.string.agama_position_locked)
            .setCheckable(true)
            .setChecked(PrefUtils.isAgamaPositionLocked(this))
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)

        menu.add(Menu.NONE, MENU_TSR_DISPLAY, Menu.NONE, R.string.tsr_display_priority)
            .setCheckable(true)
            .setChecked(PrefUtils.isTsrDisplayEnabled(this))
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)

        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {

            MENU_IMPORT_DATABASE -> {
                showDatabaseDialog()
                return true
            }

            MENU_TSR_DISPLAY -> {
                val enabled = !PrefUtils.isTsrDisplayEnabled(this)
                PrefUtils.setTsrDisplayEnabled(this, enabled)
                item.isChecked = enabled
                return true
            }

            MENU_AGAMA_POSITION -> {
                val locked = !PrefUtils.isAgamaPositionLocked(this)
                PrefUtils.setAgamaPositionLocked(this, locked)
                item.isChecked = locked
                Utils.updateFloatingServicePrefs(this)
                if (!locked) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.agama_position_locked)
                        .setMessage(R.string.agama_position_unlocked_description)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
                return true
            }

            R.id.menu_settings_about -> {
                showAboutDialog()
                return true
            }

            R.id.menu_settings_changelog -> {
                showChangelog()
                return true
            }

            R.id.menu_settings_support -> {
                return true
            }
        }

        return super.onOptionsItemSelected(item)
    }

    private fun showDatabaseDialog() {
        if (importingDatabase) return

        val file = File(filesDir, "speedlimits.db")

        val status = if (file.exists()) {
            val sizeMb = file.length() / (1024.0 * 1024.0)

            "Database installed\n" +
                "File: speedlimits.db\n" +
                "Size: %.1f MB".format(sizeMb)
        } else {
            "No offline database installed."
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Offline database")
            .setMessage(status)
            .setPositiveButton("Import") { _, _ ->
                selectDatabaseFile()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun selectDatabaseFile() {
        importingDatabase = true

        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        try {
            startActivityForResult(
                intent,
                REQUEST_IMPORT_DATABASE
            )
        } catch (e: Exception) {
            importingDatabase = false

            MaterialAlertDialogBuilder(this)
                .setTitle("File selection failed")
                .setMessage(e.message ?: e.toString())
                .setPositiveButton("OK", null)
                .show()
        }
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != REQUEST_IMPORT_DATABASE) return

        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            importingDatabase = false
            invalidateStates()
            return
        }

        val uri = data.data ?: return

        importingDatabase = true

        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Importing database")
            .setMessage("Copying and checking database. Please wait...")
            .setCancelable(false)
            .create()

        progressDialog.show()

        lifecycleScope.launch {
            val tempFile = File(filesDir, "speedlimits_import.tmp")
            val targetFile = File(filesDir, "speedlimits.db")

            try {
                stopService(
                    Intent(
                        this@SettingsActivity,
                        LimitService::class.java
                    )
                )

                val segmentCount = withContext(Dispatchers.IO) {
                    try {
                        tempFile.delete()

                        val input = contentResolver.openInputStream(uri)
                            ?: error("Unable to open selected file")

                        val expectedBytes = runCatching {
                            contentResolver.query(
                                uri, arrayOf(OpenableColumns.SIZE), null, null, null
                            )?.use { cursor ->
                                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                                    cursor.getLong(0).takeIf { it > 0L }
                                } else {
                                    null
                                }
                            }
                        }.getOrNull()

                        input.use { source ->
                            if (expectedBytes != null) {
                                check(filesDir.usableSpace >= expectedBytes) {
                                    "Not enough free storage to import the database."
                                }
                            }

                            tempFile.outputStream().use { destination ->
                                val buffer = ByteArray(1024 * 1024)
                                var copied = 0L
                                var lastUpdate = 0L

                                while (true) {
                                    ensureActive()
                                    val length = source.read(buffer)
                                    if (length < 0) break
                                    if (length == 0) continue
                                    destination.write(buffer, 0, length)
                                    copied += length

                                    val now = android.os.SystemClock.elapsedRealtime()
                                    if (now - lastUpdate >= 250L) {
                                        lastUpdate = now
                                        val mb = copied / (1024L * 1024L)
                                        val progress = if (expectedBytes != null) {
                                            val percent = (100.0 * copied / expectedBytes)
                                                .toInt().coerceIn(0, 100)
                                            "Copying database: $percent% ($mb MB)"
                                        } else {
                                            "Copying database: $mb MB"
                                        }
                                        withContext(Dispatchers.Main) {
                                            progressDialog.setMessage(progress)
                                        }
                                    }
                                }

                                destination.fd.sync()
                            }
                        }

                        check(tempFile.length() > 0) {
                            "Selected file is empty"
                        }

                        withContext(Dispatchers.Main) {
                            progressDialog.setMessage(
                                "Checking SQLite database integrity. Please wait..."
                            )
                        }

                        val count = validateDatabase(tempFile)

                        Os.rename(
                            tempFile.absolutePath,
                            targetFile.absolutePath
                        )

                        count

                    } finally {
                        tempFile.delete()
                    }
                }

                progressDialog.dismiss()
                importingDatabase = false

                MaterialAlertDialogBuilder(this@SettingsActivity)
                    .setTitle("Database imported")
                    .setMessage(
                        "Offline database installed successfully.\n\n" +
                            "Road segments: $segmentCount\n\n" +
                            "Velociraptor is ready for offline use."
                    )
                    .setPositiveButton("OK") { _, _ ->
                        invalidateStates()
                    }
                    .setOnCancelListener {
                        invalidateStates()
                    }
                    .show()

            } catch (e: CancellationException) {
                progressDialog.dismiss()
                importingDatabase = false
                throw e

            } catch (e: Exception) {
                progressDialog.dismiss()
                importingDatabase = false

                MaterialAlertDialogBuilder(this@SettingsActivity)
                    .setTitle("Import failed")
                    .setMessage(
                        (e.message ?: e.toString()) +
                            "\n\nThe previous database has been preserved."
                    )
                    .setPositiveButton("OK") { _, _ ->
                        invalidateStates()
                    }
                    .show()
            }
        }
    }

    private fun validateDatabase(file: File): Long {
        val db = SQLiteDatabase.openDatabase(
            file.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        )

        try {
            db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'table' " +
                    "AND UPPER(sql) LIKE '%VIRTUAL TABLE%' LIMIT 1",
                null
            ).use { cursor ->
                check(!cursor.moveToFirst()) {
                    "Unsupported virtual table. Import an Android-compatible database without R-tree."
                }
            }

            db.rawQuery(
                "PRAGMA integrity_check",
                null
            ).use { cursor ->
                check(
                    cursor.moveToFirst() &&
                        cursor.getString(0) == "ok"
                ) {
                    "SQLite integrity check failed"
                }
            }

            db.rawQuery(
                """
                SELECT id, road, name, geometry, direction,
                       forward_limit, backward_limit,
                       forward_source, backward_source
                FROM segments
                LIMIT 1
                """.trimIndent(),
                null
            ).use { cursor ->
                check(cursor.moveToFirst()) {
                    "No road segments found"
                }
            }

            db.rawQuery(
                """
                SELECT id, min_lon, max_lon, min_lat, max_lat
                FROM spatial
                LIMIT 1
                """.trimIndent(),
                null
            ).use { cursor ->
                check(cursor.moveToFirst()) {
                    "Spatial index is empty"
                }
            }

            db.rawQuery(
                "SELECT COUNT(*) FROM segments",
                null
            ).use { cursor ->
                check(cursor.moveToFirst()) {
                    "Unable to count road segments"
                }

                val count = cursor.getLong(0)

                check(count > 0) {
                    "Database contains no roads"
                }

                val spatialCount = db.rawQuery(
                    "SELECT COUNT(*) FROM spatial", null
                ).use { spatialCursor ->
                    check(spatialCursor.moveToFirst()) {
                        "Unable to count spatial records"
                    }
                    spatialCursor.getLong(0)
                }

                check(spatialCount == count) {
                    "Road and spatial record counts do not match."
                }

                return count
            }

        } finally {
            db.close()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(
            "selectedItemId",
            binding.bottomNavigation.selectedItemId
        )

        super.onSaveInstanceState(outState)
    }

    private fun showAboutDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(
                getString(
                    R.string.about_dialog_title,
                    BuildConfig.VERSION_NAME
                )
            )
            .setMessage(getString(R.string.about_body).parseAsHtml())
            .setPositiveButton(R.string.terms) { _, _ ->
                showTermsDialog()
            }
            .setNegativeButton(R.string.licenses) { _, _ ->
                startActivity(
                    Intent(
                        this@SettingsActivity,
                        OssLicensesMenuActivity::class.java
                    )
                )
            }
            .setIcon(R.mipmap.ic_launcher)
            .show()
    }

    private fun showTermsDialog() {
        var builder = MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.terms_body).parseAsHtml())
            .setNeutralButton(R.string.privacy_policy, null)

        if (!PrefUtils.isTermsAccepted(this)) {
            builder = builder
                .setCancelable(false)
                .setPositiveButton(R.string.accept) { d, _ ->
                    PrefUtils.setTermsAccepted(
                        this@SettingsActivity,
                        true
                    )
                    d.dismiss()
                }
        }

        val dialog = builder.create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener {
                    Utils.openLink(
                        this,
                        binding.mainView,
                        PRIVACY_URL
                    )
                }
        }

        dialog.show()
    }

    private fun showChangelog() {
        ChangelogDialogFragment.newInstance()
            .show(
                supportFragmentManager,
                "CHANGELOG_DIALOG"
            )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)

        if (hasFocus && !importingDatabase) {
            invalidateStates()
        }
    }

    private fun invalidateStates() {
        if (importingDatabase) return

        val permissionGranted =
            Utils.isLocationPermissionGranted(this)

        val overlayEnabled =
            Settings.canDrawOverlays(this)

        if (permissionGranted && overlayEnabled) {
            startLimitService(true)
        }
    }

    private fun startLimitService(start: Boolean) {
        if (importingDatabase && start) return

        val intent = Intent(this, LimitService::class.java)

        if (!start) {
            intent.putExtra(LimitService.EXTRA_CLOSE, true)
        }

        try {
            startService(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
