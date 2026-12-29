/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.UserDataManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.input.handwriting.OnlineHandwriting
import org.fcitx.fcitx5.android.input.handwriting.PersonalHandwriting
import org.fcitx.fcitx5.android.ui.common.withLoadingDialog
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.buildDocumentsProviderIntent
import org.fcitx.fcitx5.android.utils.buildPrimaryStorageIntent
import org.fcitx.fcitx5.android.utils.formatDateTime
import org.fcitx.fcitx5.android.utils.importErrorDialog
import org.fcitx.fcitx5.android.utils.iso8601UTCDateTime
import org.fcitx.fcitx5.android.utils.queryFileName
import org.fcitx.fcitx5.android.utils.toast

class AdvancedSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().advanced) {

    private val viewModel: MainViewModel by activityViewModels()

    private var exportTimestamp = System.currentTimeMillis()

    private lateinit var exportLauncher: ActivityResultLauncher<String>

    private lateinit var importLauncher: ActivityResultLauncher<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        importLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val cr = ctx.contentResolver
                lifecycleScope.withLoadingDialog(ctx) {
                    val name = cr.queryFileName(uri) ?: return@withLoadingDialog
                    if (!name.endsWith(".zip")) {
                        ctx.importErrorDialog(R.string.exception_user_data_filename, name)
                        return@withLoadingDialog
                    }
                    try {
                        // stop fcitx before overwriting files
                        FcitxDaemon.stopFcitx()
                        val metadata = withContext(Dispatchers.IO) {
                            val inputStream = cr.openInputStream(uri)!!
                            UserDataManager.import(inputStream).getOrThrow()
                        }
                        AppUtil.showRestartNotification(ctx)
                        val exportTime = formatDateTime(metadata.exportTime)
                        ctx.toast(getString(R.string.user_data_imported, exportTime))
                        // delay exit to ensure Notification and Toast has been created
                        lifecycleScope.launch {
                            delay(400L)
                            AppUtil.exit()
                        }
                    } catch (e: Exception) {
                        // restart fcitx in case importing failed
                        FcitxDaemon.startFcitx()
                        ctx.importErrorDialog(e)
                    }
                }
            }
        exportLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                lifecycleScope.withLoadingDialog(ctx) {
                    try {
                        withContext(Dispatchers.IO) {
                            val outputStream = ctx.contentResolver.openOutputStream(uri)!!
                            UserDataManager.export(outputStream, exportTimestamp).getOrThrow()
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        ctx.toast(e)
                    }
                }
            }
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        val ctx = requireContext()
        screen.addPreference(R.string.handwriting_ai_settings, R.string.handwriting_ai_summary) {
            showHandwritingAiSettings()
        }
        screen.addPreference(R.string.handwriting_ai_clear_samples) {
            AlertDialog.Builder(ctx)
                .setMessage(R.string.handwriting_ai_clear_samples)
                .setPositiveButton(android.R.string.ok) { _, _ -> PersonalHandwriting.clear(ctx) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        screen.addPreference(
            R.string.browse_user_data_dir,
            onClick = {
                try {
                    ctx.startActivity(buildDocumentsProviderIntent())
                } catch (e: Exception) {
                    ctx.toast(e)
                }
            },
            onLongClick = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ({
                try {
                    ctx.startActivity(buildPrimaryStorageIntent())
                } catch (e: Exception) {
                    ctx.toast(e)
                }
            }) else null
        )
        screen.addPreference(R.string.export_user_data) {
            lifecycleScope.withLoadingDialog(ctx) {
                viewModel.fcitx.runOnReady {
                    save()
                }
                exportTimestamp = System.currentTimeMillis()
                exportLauncher.launch("fcitx5-android_${iso8601UTCDateTime(exportTimestamp)}.zip")
            }
        }
        screen.addPreference(R.string.import_user_data) {
            AlertDialog.Builder(ctx)
                .setIconAttribute(android.R.attr.alertDialogIcon)
                .setTitle(R.string.import_user_data)
                .setMessage(R.string.confirm_import_user_data)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    importLauncher.launch("application/zip")
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun showHandwritingAiSettings() {
        val ctx = requireContext()
        val current = OnlineHandwriting.load(ctx)
        val fields = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
        }
        fun field(label: Int, value: String, type: Int) = EditText(ctx).apply {
            inputType = type
            setSingleLine(true)
            setHint(label)
            setText(value)
            fields.addView(this)
        }
        val endpoint = field(R.string.handwriting_ai_endpoint,
            current?.endpoint ?: OnlineHandwriting.DEFAULT_ENDPOINT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val model = field(R.string.handwriting_ai_model,
            current?.model ?: OnlineHandwriting.DEFAULT_MODEL, InputType.TYPE_CLASS_TEXT)
        val key = field(R.string.handwriting_ai_key, current?.key.orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.handwriting_ai_settings)
            .setMessage(R.string.handwriting_ai_summary)
            .setView(fields)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .apply {
                if (current != null) {
                    setNeutralButton(R.string.handwriting_ai_disable) { _, _ -> OnlineHandwriting.clear(ctx) }
                }
            }.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val config = OnlineHandwriting.Config(endpoint.text.toString().trim(),
                model.text.toString().trim(), key.text.toString().trim())
            if (!config.isValid()) {
                ctx.toast(getString(R.string.handwriting_ai_invalid))
                return@setOnClickListener
            }
            if (runCatching { OnlineHandwriting.save(ctx, config) }.isSuccess) dialog.dismiss()
            else ctx.toast(getString(R.string.handwriting_ai_save_failed))
        }
    }
}
