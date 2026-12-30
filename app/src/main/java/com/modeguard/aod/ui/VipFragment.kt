package com.modeguard.aod.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import com.modeguard.aod.R
import com.modeguard.aod.core.PermissionHelper
import com.modeguard.aod.core.VipAlertPlayer
import com.modeguard.aod.data.AppPrefs
import com.modeguard.aod.data.PhoneUtils
import com.modeguard.aod.data.VipContact
import com.modeguard.aod.widget.ModeGuardWidgetProvider
import org.json.JSONObject
import java.util.Calendar

class VipFragment : Fragment(), RefreshableTab {

    private lateinit var avatarsDynamic: LinearLayout
    private lateinit var emptyState: View
    private lateinit var allowDndDesc: TextView
    private lateinit var switchBypassDnd: MaterialSwitch
    private lateinit var switchVipEnabled: MaterialSwitch
    private lateinit var switchRepeatCaller: MaterialSwitch
    private lateinit var quietHoursTitle: TextView
    private lateinit var btnQuietStart: TextView
    private lateinit var btnQuietEnd: TextView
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

        val vipScroll = view.findViewById<View>(R.id.vip_scroll)
        val baseBottomPad = vipScroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(vipScroll) { v, insets ->
            val navBottom = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            ).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBottom)
            insets
        }
        ViewCompat.requestApplyInsets(vipScroll)

        avatarsDynamic = view.findViewById(R.id.vip_avatars_dynamic)
        emptyState = view.findViewById(R.id.vip_empty_state)
        allowDndDesc = view.findViewById(R.id.vip_allow_dnd_desc)
        switchBypassDnd = view.findViewById(R.id.switch_vip_bypass_dnd)
        switchVipEnabled = view.findViewById(R.id.switch_vip_enabled)
        switchRepeatCaller = view.findViewById(R.id.switch_repeat_caller)
        quietHoursTitle = view.findViewById(R.id.vip_quiet_hours_title)
        btnQuietStart = view.findViewById(R.id.btn_quiet_start)
        btnQuietEnd = view.findViewById(R.id.btn_quiet_end)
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

        view.findViewById<View>(R.id.row_quiet_hours).setOnClickListener {
            openQuietTimePicker(host, pickStart = true, chainToEnd = true)
        }
        btnQuietStart.setOnClickListener {
            openQuietTimePicker(host, pickStart = true, chainToEnd = false)
        }
        btnQuietEnd.setOnClickListener {
            openQuietTimePicker(host, pickStart = false, chainToEnd = false)
        }

        switchQuietHours.setOnCheckedChangeListener { _, checked ->
            if (suppress) return@setOnCheckedChangeListener
            val current = AppPrefs.getQuietHours(host)
            AppPrefs.setQuietHours(host, current.copy(enabled = checked))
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
        val quietHours = AppPrefs.getQuietHours(ctx)
        suppress = true
        switchBypassDnd.isChecked = bypass
        switchVipEnabled.isChecked = AppPrefs.isVipEnabled(ctx)
        switchRepeatCaller.isChecked = AppPrefs.isRepeatCallerEnabled(ctx)
        switchQuietHours.isChecked = quietHours.enabled
        suppress = false

        val startLabel = formatMinutesOfDay(ctx, quietHours.startMinutes)
        val endLabel = formatMinutesOfDay(ctx, quietHours.endMinutes)
        quietHoursTitle.text = if (quietHours.enabled) {
            getString(R.string.people_quiet_hours_active, startLabel, endLabel)
        } else {
            getString(R.string.people_quiet_hours_off)
        }
        btnQuietStart.text = getString(R.string.people_quiet_start_pill, startLabel)
        btnQuietEnd.text = getString(R.string.people_quiet_end_pill, endLabel)
        val pillAlpha = if (quietHours.enabled) 1.0f else 0.72f
        btnQuietStart.alpha = pillAlpha
        btnQuietEnd.alpha = pillAlpha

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

        renderRecentBreakthroughs(ctx)
    }

    private fun openQuietTimePicker(host: MainActivity, pickStart: Boolean, chainToEnd: Boolean) {
        val tag = if (pickStart) "quiet_start_picker" else "quiet_end_picker"
        if (parentFragmentManager.findFragmentByTag(tag) != null) return

        val current = AppPrefs.getQuietHours(host)
        val initialMinutes = if (pickStart) current.startMinutes else current.endMinutes
        val timeFormat = if (DateFormat.is24HourFormat(host)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H

        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(timeFormat)
            .setHour((initialMinutes / 60).coerceIn(0, 23))
            .setMinute((initialMinutes % 60).coerceIn(0, 59))
            .setTitleText(if (pickStart) "Quiet Hours Start" else "Quiet Hours End")
            .build()

        picker.addOnPositiveButtonClickListener {
            val pickedMinutes = picker.hour * 60 + picker.minute
            val latest = AppPrefs.getQuietHours(host)
            val updated = if (pickStart) {
                latest.copy(startMinutes = pickedMinutes)
            } else {
                latest.copy(endMinutes = pickedMinutes)
            }
            AppPrefs.setQuietHours(host, updated)
            refreshUi()
            if (pickStart && chainToEnd) {
                openQuietTimePicker(host, pickStart = false, chainToEnd = false)
            }
        }

        picker.show(parentFragmentManager, tag)
    }

    private fun formatMinutesOfDay(ctx: android.content.Context, minutesOfDay: Int): String {
        val clamped = minutesOfDay.coerceIn(0, 1439)
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, clamped / 60)
            set(Calendar.MINUTE, clamped % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return DateFormat.getTimeFormat(ctx).format(cal.time)
    }

    private fun renderRecentBreakthroughs(ctx: android.content.Context) {
        val entries = AppPrefs.getRecentBreakthroughs(ctx).take(2)

        recentContainer.removeAllViews()
        recentEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        entries.forEachIndexed { idx, entry ->
            val label = entry.label.ifBlank { entry.phoneE164 }
            val relTime = DateUtils.getRelativeTimeSpanString(entry.timestampMs).toString()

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
