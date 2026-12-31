/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.UserDataManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.input.handwriting.OnlineHandwriting
import org.fcitx.fcitx5.android.input.handwriting.ImportedHandwriting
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
    private lateinit var handwritingSamplesLauncher: ActivityResultLauncher<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handwritingSamplesLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            val ctx = requireContext()
            lifecycleScope.withLoadingDialog(ctx) {
                try {
                    val count = withContext(Dispatchers.IO) {
                        val input = requireNotNull(ctx.contentResolver.openInputStream(uri))
                        input.use { ImportedHandwriting.replace(ctx, it) }
                    }
                    ctx.toast(getString(R.string.handwriting_import_done, count))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ctx.toast(R.string.handwriting_import_failed)
                }
            }
        }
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
        screen.addPreference(R.string.handwriting_import_title, R.string.handwriting_import_summary) {
            handwritingSamplesLauncher.launch("*/*")
        }
        screen.addPreference(R.string.handwriting_import_clear) {
            AlertDialog.Builder(ctx)
                .setMessage(R.string.handwriting_import_clear)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    lifecycleScope.launch {
                        try {
                            withContext(Dispatchers.IO) { ImportedHandwriting.clear(ctx) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            ctx.toast(R.string.handwriting_ai_save_failed)
                        }
                    }
                }.show()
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
        val providers = OnlineHandwriting.loadProviders(ctx)
        val names = listOf(getString(R.string.handwriting_ai_disable)) + providers.entries.map { it.name }
        AlertDialog.Builder(ctx)
            .setTitle(R.string.handwriting_ai_providers)
            .setSingleChoiceItems(names.toTypedArray(), providers.active + 1) { dialog, index ->
                if (saveHandwritingProviders(providers.copy(active = index - 1))) dialog.dismiss()
            }
            .setPositiveButton(R.string.handwriting_ai_add_provider) { _, _ -> editHandwritingProvider(providers, -1) }
            .setNegativeButton(android.R.string.cancel, null)
            .apply {
                if (providers.entries.isNotEmpty()) {
                    setNeutralButton(R.string.handwriting_ai_edit_provider) { _, _ ->
                        AlertDialog.Builder(ctx)
                            .setTitle(R.string.handwriting_ai_edit_provider)
                            .setItems(names.drop(1).toTypedArray()) { _, index -> editHandwritingProvider(providers, index) }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }
            }.show()
    }

    private fun saveHandwritingProviders(providers: OnlineHandwriting.Providers): Boolean {
        val ctx = requireContext()
        if (runCatching { OnlineHandwriting.saveProviders(ctx, providers) }.isSuccess) return true
        ctx.toast(getString(R.string.handwriting_ai_save_failed))
        return false
    }

    private fun editHandwritingProvider(providers: OnlineHandwriting.Providers, index: Int) {
        val ctx = requireContext()
        val provider = providers.entries.getOrNull(index)
        val current = provider?.config
        val fields = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(TextView(ctx).apply { setText(R.string.handwriting_ai_summary) })
        }
        fun field(label: Int, value: String, type: Int) = EditText(ctx).apply {
            setSingleLine(true)
            inputType = type
            setHint(label)
            setText(value)
            fields.addView(this)
        }
        val name = field(R.string.handwriting_ai_provider_name, provider?.name.orEmpty(), InputType.TYPE_CLASS_TEXT)
        val endpoint = field(R.string.handwriting_ai_endpoint,
            current?.endpoint ?: OnlineHandwriting.DEFAULT_ENDPOINT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val model = field(R.string.handwriting_ai_model,
            current?.model ?: OnlineHandwriting.DEFAULT_MODEL, InputType.TYPE_CLASS_TEXT)
        val key = field(R.string.handwriting_ai_key, current?.key.orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val listModels = Button(ctx).apply { setText(R.string.handwriting_ai_get_models) }
        val testConnection = Button(ctx).apply { setText(R.string.handwriting_ai_test_connection) }
        for (button in listOf(listModels, testConnection)) fields.addView(button)
        val status = TextView(ctx).apply {
            accessibilityLiveRegion = TextView.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        fields.addView(status)
        val scroll = ScrollView(ctx).apply { addView(fields) }
        fun readConfig() = OnlineHandwriting.Config(endpoint.text.toString().trim(),
            model.text.toString().trim(), key.text.toString().trim())
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.handwriting_ai_settings)
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .apply {
                if (current != null) {
                    setNeutralButton(R.string.handwriting_ai_delete_provider) { _, _ ->
                        AlertDialog.Builder(ctx)
                            .setMessage(getString(R.string.handwriting_ai_confirm_delete, provider?.name.orEmpty()))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                val entries = providers.entries.toMutableList().apply { removeAt(index) }
                                val active = when {
                                    providers.active == index -> -1
                                    providers.active > index -> providers.active - 1
                                    else -> providers.active
                                }
                                saveHandwritingProviders(OnlineHandwriting.Providers(entries, active))
                                showHandwritingAiSettings()
                            }.show()
                    }
                }
            }.show()
        var requestJob: Job? = null
        dialog.setOnDismissListener { requestJob?.cancel() }

        fun <T> runCheck(config: OnlineHandwriting.Config, check: () -> T, onResult: (T) -> Unit) {
            if (requestJob?.isActive == true) return
            listModels.isEnabled = false
            testConnection.isEnabled = false
            status.setText(R.string.handwriting_ai_checking)
            requestJob = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { check() }
                    if (dialog.isShowing && readConfig() == config) onResult(result)
                    else status.text = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status.text = when {
                        readConfig() != config -> ""
                        e is OnlineHandwriting.HttpFailure && e.status in listOf(401, 403) ->
                            getString(R.string.handwriting_ai_auth_failed, e.status)
                        e is OnlineHandwriting.HttpFailure -> getString(R.string.handwriting_ai_http_failed, e.status)
                        else -> getString(R.string.handwriting_ai_failed)
                    }
                } finally {
                    listModels.isEnabled = true
                    testConnection.isEnabled = true
                }
            }
        }

        listModels.setOnClickListener {
            val config = readConfig()
            if (!config.hasCredentials()) {
                status.setText(R.string.handwriting_ai_missing_credentials)
                return@setOnClickListener
            }
            runCheck(config, { OnlineHandwriting.listModels(config) }) { models ->
                if (models.isEmpty()) {
                    status.setText(R.string.handwriting_ai_no_models)
                } else {
                    status.text = ""
                    AlertDialog.Builder(ctx)
                        .setTitle(R.string.handwriting_ai_get_models)
                        .setItems(models.toTypedArray()) { _, index ->
                            model.setText(models[index])
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
        testConnection.setOnClickListener {
            val config = readConfig()
            if (!config.isValid()) {
                status.setText(R.string.handwriting_ai_invalid)
                return@setOnClickListener
            }
            runCheck(config, { OnlineHandwriting.testConnection(config) }) { passed ->
                status.setText(if (passed) R.string.handwriting_ai_test_passed else R.string.handwriting_ai_test_no_result)
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val config = readConfig()
            val providerName = name.text.toString().trim()
            if (providerName.isEmpty()) {
                name.error = getString(R.string.handwriting_ai_provider_name)
                return@setOnClickListener
            }
            if (!config.isValid()) {
                ctx.toast(getString(R.string.handwriting_ai_invalid))
                return@setOnClickListener
            }
            val entry = OnlineHandwriting.Provider(providerName, config)
            val entries = providers.entries.toMutableList()
            if (index < 0) entries.add(entry) else entries[index] = entry
            val active = if (providers.entries.isEmpty()) 0 else providers.active
            if (saveHandwritingProviders(OnlineHandwriting.Providers(entries, active))) {
                dialog.dismiss()
                showHandwritingAiSettings()
            }
        }
    }
}
