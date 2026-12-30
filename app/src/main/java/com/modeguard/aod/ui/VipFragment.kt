package com.modeguard.aod.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.modeguard.aod.R
import com.modeguard.aod.core.DndController
import com.modeguard.aod.core.GuardMode
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.core.VipAlertPlayer
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.widget.ModeGuardWidgetProvider

class VipFragment : Fragment(), RefreshableTab {

    private lateinit var switchTotalSilent: MaterialSwitch
    private lateinit var switchVipBypass: MaterialSwitch
    private lateinit var vipBypassDesc: TextView
    private lateinit var switchVipEnabled: MaterialSwitch
    private lateinit var switchRepeatCaller: MaterialSwitch
    private lateinit var vipListHeader: TextView
    private lateinit var vipContainer: LinearLayout
    private lateinit var vipEmpty: TextView

    private var suppress = false

    private val phonePermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            (activity as? MainActivity)?.refreshActiveTab()
        }

    private val pickContactLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val uri = result.data?.data ?: return@registerForActivityResult
            savePickedContact(uri)
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_vip, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val host = requireActivity() as MainActivity

        switchTotalSilent = view.findViewById(R.id.switch_total_silent_dnd)
        switchVipBypass = view.findViewById(R.id.switch_vip_bypass_dnd)
        vipBypassDesc = view.findViewById(R.id.vip_bypass_desc)
        switchVipEnabled = view.findViewById(R.id.switch_vip_enabled)
        switchRepeatCaller = view.findViewById(R.id.switch_repeat_caller)
        vipListHeader = view.findViewById(R.id.vip_list_header)
        vipContainer = view.findViewById(R.id.vip_contacts_container)
        vipEmpty = view.findViewById(R.id.vip_empty_text)

        switchTotalSilent.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            if (checked && !host.requireProAccess("Total Silent DND")) {
                resetSwitch(switchTotalSilent, false)
                return@setOnCheckedChangeListener
            }
            val ok = host.applyMode(if (checked) GuardMode.TOTAL_DND else GuardMode.RING)
            if (!ok && checked) resetSwitch(switchTotalSilent, false)
        }

        switchVipBypass.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            AppPrefs.setVipBypassTotalSilent(host, checked)
            refreshUi()
            ModeGuardWidgetProvider.refreshAll(host)
        }

        switchVipEnabled.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            if (checked && !host.requireProAccess("VIP Ringtone Override")) {
                resetSwitch(switchVipEnabled, false)
                return@setOnCheckedChangeListener
            }
            AppPrefs.setVipEnabled(host, checked)
            if (checked && !PermissionHelper.hasPhone(host)) requestPhonePerms()
            ModeGuardWidgetProvider.refreshAll(host)
        }

        switchRepeatCaller.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            if (checked && !host.requireProAccess("Repeat Caller Breakthrough")) {
                resetSwitch(switchRepeatCaller, false)
                return@setOnCheckedChangeListener
            }
            AppPrefs.setRepeatCallerEnabled(host, checked)
            if (checked && !PermissionHelper.hasPhone(host)) requestPhonePerms()
        }

        view.findViewById<MaterialButton>(R.id.btn_pick_vip).setOnClickListener {
            if (!host.requireProAccess("VIP Contacts")) return@setOnClickListener
            try {
                pickContactLauncher.launch(
                    Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
                )
            } catch (_: Exception) {
                showAddDialog(host)
            }
        }
        view.findViewById<MaterialButton>(R.id.btn_add_vip_manual).setOnClickListener {
            if (host.requireProAccess("VIP Contacts")) showAddDialog(host)
        }
        view.findViewById<MaterialButton>(R.id.btn_test_vip_ringtone).setOnClickListener {
            VipAlertPlayer.startAlert(host, "Test VIP", isTest = true, maxDurationMs = 5_000L)
            host.toast("Playing your original phone ringtone (5s)")
        }

        refreshUi()
    }

    override fun refreshUi() {
        val ctx = context ?: return
        val bypass = AppPrefs.isVipBypassTotalSilent(ctx)

        suppress = true
        switchTotalSilent.isChecked = DndController.getCurrentMode(ctx) == GuardMode.TOTAL_DND
        switchVipBypass.isChecked = bypass
        switchVipEnabled.isChecked = AppPrefs.isVipEnabled(ctx)
        switchRepeatCaller.isChecked = AppPrefs.isRepeatCallerEnabled(ctx)
        suppress = false

        vipBypassDesc.text = if (bypass) {
            "ON: VIP calls play your original ringtone"
        } else {
            "OFF: Even VIP calls stay totally silent"
        }
        vipBypassDesc.setTextColor(
            ContextCompat.getColor(ctx, if (bypass) R.color.mode_ring else R.color.text_secondary)
        )

        val contacts = AppPrefs.getVipContacts(ctx)
        vipListHeader.text = "VIP CONTACTS (${contacts.size})"
        vipContainer.removeAllViews()
        vipEmpty.visibility = if (contacts.isEmpty()) View.VISIBLE else View.GONE

        val inflater = LayoutInflater.from(ctx)
        contacts.forEach { contact ->
            val row = inflater.inflate(R.layout.item_vip_contact, vipContainer, false)
            row.findViewById<TextView>(R.id.vip_avatar).text =
                contact.name.firstOrNull()?.uppercaseChar()?.toString() ?: "V"
            row.findViewById<TextView>(R.id.vip_name).text = contact.name
            row.findViewById<TextView>(R.id.vip_phone).text = contact.phone
            row.findViewById<ImageButton>(R.id.vip_delete_btn).setOnClickListener {
                AppPrefs.removeVipContact(ctx, contact.phone)
                refreshUi()
                (activity as? MainActivity)?.toast("Removed ${contact.name}")
            }
            vipContainer.addView(row)
        }
    }

    private fun resetSwitch(sw: MaterialSwitch, value: Boolean) {
        suppress = true
        sw.isChecked = value
        suppress = false
    }

    private fun requestPhonePerms() {
        phonePermLauncher.launch(
            arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)
        )
    }

    private fun savePickedContact(uri: Uri) {
        val host = activity as? MainActivity ?: return
        val cols = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        try {
            host.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0) ?: "VIP"
                    val phone = c.getString(1) ?: ""
                    if (AppPrefs.addVipContact(host, name, phone)) {
                        refreshUi()
                        host.toast("Added $name to VIPs")
                        if (!PermissionHelper.hasPhone(host)) requestPhonePerms()
                    } else {
                        host.toast("Already saved or invalid number")
                    }
                }
            }
        } catch (_: Exception) {
            showAddDialog(host)
        }
    }

    private fun showAddDialog(host: MainActivity) {
        val container = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 28, 56, 8)
        }
        val nameInput = EditText(host).apply {
            hint = "Name (e.g., Mom, Dad)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val phoneInput = EditText(host).apply {
            hint = "Phone number"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        container.addView(nameInput)
        container.addView(phoneInput)

        MaterialAlertDialogBuilder(host)
            .setTitle("Add VIP Contact")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                if (AppPrefs.addVipContact(host, nameInput.text.toString(), phoneInput.text.toString())) {
                    refreshUi()
                    host.toast("Added VIP contact")
                    if (!PermissionHelper.hasPhone(host)) requestPhonePerms()
                } else {
                    host.toast("Enter a valid number (not already saved)")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
