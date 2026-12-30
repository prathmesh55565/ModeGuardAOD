package com.modeguard.aod.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.text.InputType
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.modeguard.aod.R
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.core.VipAlertPlayer
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.data.PhoneUtils
import com.modeguard.aod.data.QuietHours
import com.modeguard.aod.data.VipContact
import com.modeguard.aod.widget.ModeGuardWidgetProvider
import org.json.JSONObject

class VipFragment : Fragment(), RefreshableTab {

    private lateinit var avatarsDynamic: LinearLayout
    private lateinit var emptyState: View
    private lateinit var allowDndDesc: TextView
    private lateinit var switchBypassDnd: MaterialSwitch
    private lateinit var switchVipEnabled: MaterialSwitch
    private lateinit var switchRepeatCaller: MaterialSwitch
    private lateinit var switchQuietHours: MaterialSwitch
    private lateinit var recentContainer: LinearLayout
    private lateinit var recentEmpty: TextView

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

        avatarsDynamic = view.findViewById(R.id.vip_avatars_dynamic)
        emptyState = view.findViewById(R.id.vip_empty_state)
        allowDndDesc = view.findViewById(R.id.vip_allow_dnd_desc)
        switchBypassDnd = view.findViewById(R.id.switch_vip_bypass_dnd)
        switchVipEnabled = view.findViewById(R.id.switch_vip_enabled)
        switchRepeatCaller = view.findViewById(R.id.switch_repeat_caller)
        switchQuietHours = view.findViewById(R.id.switch_quiet_hours)
        recentContainer = view.findViewById(R.id.recent_breakthroughs_container)
        recentEmpty = view.findViewById(R.id.recent_breakthroughs_empty)

        view.findViewById<View>(R.id.btn_add_vip).setOnClickListener {
            if (!host.requireProAccess("Priority People")) return@setOnClickListener
            showAddMethodDialog(host)
        }

        switchBypassDnd.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            AppPrefs.setVipBypassTotalSilent(host, checked)
            refreshUi()
            ModeGuardWidgetProvider.refreshAll(host)
        }

        switchVipEnabled.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            if (checked && !host.requireProAccess("Alarm Volume Override")) {
                resetSwitch(switchVipEnabled, false)
                return@setOnCheckedChangeListener
            }
            AppPrefs.setVipEnabled(host, checked)
            if (checked && !PermissionHelper.hasPhone(host)) requestPhonePerms()
            ModeGuardWidgetProvider.refreshAll(host)
        }

        switchRepeatCaller.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            if (checked && !host.requireProAccess("Repeat Callers")) {
                resetSwitch(switchRepeatCaller, false)
                return@setOnCheckedChangeListener
            }
            AppPrefs.setRepeatCallerEnabled(host, checked)
            if (checked && !PermissionHelper.hasPhone(host)) requestPhonePerms()
        }

        switchQuietHours.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            AppPrefs.setQuietHours(
                host,
                QuietHours(enabled = checked, startMinutes = 23 * 60, endMinutes = 7 * 60)
            )
            refreshUi()
        }

        view.findViewById<View>(R.id.btn_test_ring).setOnClickListener {
            VipAlertPlayer.startAlert(host, "Test Priority Call", isTest = true, maxDurationMs = 5_000L)
            host.toast("Playing 5s test ring")
        }

        refreshUi()
    }

    override fun refreshUi() {
        val ctx = context ?: return
        val host = activity as? MainActivity ?: return

        val bypass = AppPrefs.isVipBypassTotalSilent(ctx)
        suppress = true
        switchBypassDnd.isChecked = bypass
        switchVipEnabled.isChecked = AppPrefs.isVipEnabled(ctx)
        switchRepeatCaller.isChecked = AppPrefs.isRepeatCallerEnabled(ctx)
        switchQuietHours.isChecked = AppPrefs.getQuietHours(ctx).enabled
        suppress = false

        allowDndDesc.text = getString(
            if (bypass) R.string.people_allow_dnd_on else R.string.people_allow_dnd_off
        )

        val contacts = AppPrefs.getVipContacts(ctx)
        avatarsDynamic.removeAllViews()
        emptyState.visibility = if (contacts.isEmpty()) View.VISIBLE else View.GONE

        val now = System.currentTimeMillis()
        val inflater = LayoutInflater.from(ctx)
        contacts.forEach { contact ->
            val item = inflater.inflate(R.layout.item_vip_avatar, avatarsDynamic, false)
            val initial = item.findViewById<TextView>(R.id.vip_avatar_initial)
            val label = item.findViewById<TextView>(R.id.vip_avatar_label)
            val snoozeDot = item.findViewById<View>(R.id.vip_snooze_dot)

            initial.text = contact.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "V"
            label.text = contact.name.trim().substringBefore(" ")
            snoozeDot.visibility = if (contact.snoozeUntilMs > now) View.VISIBLE else View.GONE

            item.setOnClickListener { showContactActions(host, contact) }
            avatarsDynamic.addView(item)
        }

        renderRecentBreakthroughs(ctx, contacts)
    }

    private fun renderRecentBreakthroughs(ctx: android.content.Context, vips: List<VipContact>) {
        val region = PhoneUtils.detectDefaultRegion(ctx)
        val entries = AppPrefs.getRecentCallsMap(ctx)
            .flatMap { (number, times) -> times.map { ts -> number to ts } }
            .sortedByDescending { it.second }
            .take(2)

        recentContainer.removeAllViews()
        recentEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        entries.forEachIndexed { idx, (number, ts) ->
            val matchedName = vips.firstOrNull { PhoneUtils.matches(number, it.phoneE164, region) }?.name
            val label = matchedName ?: number
            val relTime = DateUtils.getRelativeTimeSpanString(ts).toString()

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = (52 * resources.displayMetrics.density).toInt()
            }
            val nameView = TextView(ctx).apply {
                text = label
                textSize = 15f
                setTextColor(ContextCompat.getColor(ctx, R.color.ag_ink_primary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val timeView = TextView(ctx).apply {
                text = relTime
                textSize = 12f
                setTextColor(ContextCompat.getColor(ctx, R.color.ag_ink_tertiary))
            }
            row.addView(nameView)
            row.addView(timeView)
            recentContainer.addView(row)

            if (idx == 0 && entries.size > 1) {
                recentContainer.addView(View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (0.5f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
                    )
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.ag_hairline))
                })
            }
        }
    }

    private fun showAddMethodDialog(host: MainActivity) {
        val options = arrayOf("Choose from Contacts", "Enter Phone Number")
        MaterialAlertDialogBuilder(host)
            .setTitle("Add Priority Person")
            .setItems(options) { _, which ->
                if (which == 0) {
                    try {
                        pickContactLauncher.launch(
                            Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
                        )
                    } catch (_: Exception) {
                        showManualAddDialog(host)
                    }
                } else {
                    showManualAddDialog(host)
                }
            }
            .show()
    }

    private fun showContactActions(host: MainActivity, contact: VipContact) {
        val now = System.currentTimeMillis()
        val isSnoozed = contact.snoozeUntilMs > now
        val options = if (isSnoozed) {
            arrayOf("Resume priority alerts", "Remove")
        } else {
            arrayOf("Snooze 1 hour", "Remove")
        }

        MaterialAlertDialogBuilder(host)
            .setTitle(contact.name)
            .setItems(options) { _, which ->
                if (which == 0) {
                    val newSnooze = if (isSnoozed) 0L else now + 60L * 60L * 1000L
                    updateContactSnooze(host, contact, newSnooze)
                    host.toast(if (isSnoozed) "${contact.name} resumed" else "${contact.name} snoozed for 1 hour")
                    refreshUi()
                } else {
                    AppPrefs.removeVipContact(host, contact.phone)
                    refreshUi()
                    host.toast("Removed ${contact.name}")
                }
            }
            .show()
    }

    private fun updateContactSnooze(host: MainActivity, target: VipContact, snoozeUntilMs: Long) {
        val now = System.currentTimeMillis()
        val updated = AppPrefs.getVipContacts(host).map { c ->
            if (c.phoneE164 == target.phoneE164) c.copy(snoozeUntilMs = snoozeUntilMs, updatedAt = now) else c
        }
        AppPrefs.replaceVipContactsFromRemote(host, updated)
        val payload = JSONObject()
            .put("displayName", target.name)
            .put("phoneE164", target.phoneE164)
            .put("snoozeUntilMs", snoozeUntilMs)
            .put("updatedAt", now)
            .toString()
        AppPrefs.enqueueSyncItem(host, "vip_upsert", target.phoneE164, now, now, payload)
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
                    val name = c.getString(0) ?: "Priority"
                    val phone = c.getString(1) ?: ""
                    if (AppPrefs.addVipContact(host, name, phone)) {
                        refreshUi()
                        host.toast("Added $name")
                        if (!PermissionHelper.hasPhone(host)) requestPhonePerms()
                    } else {
                        host.toast("Already added or invalid number")
                    }
                }
            }
        } catch (_: Exception) {
            showManualAddDialog(host)
        }
    }

    private fun showManualAddDialog(host: MainActivity) {
        val pad = (24 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val nameInput = EditText(host).apply {
            hint = "Name (e.g., Mummy, Papa)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val phoneInput = EditText(host).apply {
            hint = "Phone number"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        box.addView(nameInput)
        box.addView(phoneInput)

        MaterialAlertDialogBuilder(host)
            .setTitle("Add Number")
            .setView(box)
            .setPositiveButton("Add") { _, _ ->
                if (AppPrefs.addVipContact(host, nameInput.text.toString(), phoneInput.text.toString())) {
                    refreshUi()
                    host.toast("Added to Priority People")
                    if (!PermissionHelper.hasPhone(host)) requestPhonePerms()
                } else {
                    host.toast("Enter a valid number")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
