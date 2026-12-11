package io.github.shaonialife.carptocar.ui

import android.app.Activity
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import io.github.shaonialife.carptocar.R
import io.github.shaonialife.carptocar.aap.AapHeadUnitTrust
import io.github.shaonialife.carptocar.aap.AaEffectiveSizeOption
import io.github.shaonialife.carptocar.aap.AaStartAfterFocusOption
import io.github.shaonialife.carptocar.aap.AaFocusRecoveryOption
import io.github.shaonialife.carptocar.aap.AaForce48kOption
import io.github.shaonialife.carptocar.aap.AaVideoOptions
import io.github.shaonialife.carptocar.aap.AapLinkManager
import io.github.shaonialife.carptocar.aap.cert.CertificateDownload
import io.github.shaonialife.carptocar.aap.cert.PhoneCertStore
import io.github.shaonialife.carptocar.amap.AmapNaviSource
import io.github.shaonialife.carptocar.launcher.settings.DisplayPrefs
import io.github.shaonialife.carptocar.protocol.LinkProtocol
import io.github.shaonialife.carptocar.protocol.LinkRouter
import io.github.shaonialife.carptocar.util.Bg

/** The downloaded candidate stays in memory until the confirmation action. */
class AaSettingsUi(
    private val activity: Activity,
) {
    private val panel = activity.findViewById<View>(R.id.aaSettingsCard)
    private val update = activity.findViewById<TextView>(R.id.btnAaCertificateUpdate)
    private val status = activity.findViewById<TextView>(R.id.aaCertificateStatus)
    private val guide = activity.findViewById<SwitchCompat>(R.id.switchAaNavigationGuide)
    private val amap = activity.findViewById<SwitchCompat>(R.id.switchAaAmapNaviSource)
    private val trustSwitch = activity.findViewById<SwitchCompat>(R.id.switchAaTrustHeadUnit)
    private val trustStatus = activity.findViewById<TextView>(R.id.aaTrustStatus)
    private val trustButton = activity.findViewById<View>(R.id.btnAaTrustFingerprint)
    private var busy = false
    private var closed = false
    private var dialog: AlertDialog? = null
    private var message: String? = null

    init {
        val video = AaVideoOptions.read(activity)
        activity.findViewById<SwitchCompat>(R.id.switchAaVideoTestPattern).apply {
            isChecked = video.testPattern
            setOnCheckedChangeListener { _, checked -> AaVideoOptions.set(activity, "test_pattern", checked) }
        }
        // START 时机实验（AaStartAfterFocusOption）：先拿投影焦点再 START，默认关。
        activity.findViewById<SwitchCompat>(R.id.switchAaStartAfterFocus).apply {
            isChecked = AaStartAfterFocusOption.enabled
            setOnCheckedChangeListener { _, checked -> AaStartAfterFocusOption.save(activity, checked) }
        }
        // 分辨率申请口径（AaEffectiveSizeOption）：按有效区申请，默认开。
        activity.findViewById<SwitchCompat>(R.id.switchAaEffectiveCanvas).apply {
            isChecked = AaEffectiveSizeOption.enabled
            setOnCheckedChangeListener { _, checked -> AaEffectiveSizeOption.save(activity, checked) }
        }
        // 音频焦点锁死自救（AaFocusRecoveryOption）：默认开，即时生效。
        activity.findViewById<SwitchCompat>(R.id.switchAaFocusRecovery).apply {
            isChecked = AaFocusRecoveryOption.enabled
            setOnCheckedChangeListener { _, checked -> AaFocusRecoveryOption.save(activity, checked) }
        }
        // AA 申请 48k 直通（AaForce48kOption）：默认开，下次连接生效，不影响 CarPlay。
        activity.findViewById<SwitchCompat>(R.id.switchAaForce48k).apply {
            isChecked = AaForce48kOption.enabled
            setOnCheckedChangeListener { _, checked -> AaForce48kOption.save(activity, checked) }
        }
        guide.isChecked = DisplayPrefs.aaNavigationGuide(activity)
        guide.setOnCheckedChangeListener { _, checked ->
            DisplayPrefs.setAaNavigationGuide(activity, checked)
            AapLinkManager.refreshNavigationGuide()
        }
        amap.isChecked = DisplayPrefs.amapNaviSource(activity)
        amap.setOnCheckedChangeListener { _, checked ->
            DisplayPrefs.setAmapNaviSource(activity, checked)
            AmapNaviSource.setEnabled(activity, checked)
        }
        activity.findViewById<View>(R.id.btnAaAmapDiagnose).setOnClickListener {
            activity.findViewById<View>(R.id.btnAmapDiagnose).performClick()
        }
        update.setOnClickListener { download() }
        trustSwitch.isChecked = AapHeadUnitTrust.enabled(activity)
        trustSwitch.setOnCheckedChangeListener { _, checked ->
            AapHeadUnitTrust.setEnabled(activity, checked)
            message = activity.getString(R.string.aa_cert_trust_toggle)
            refresh()
        }
        trustButton.setOnClickListener {
            val sha = AapHeadUnitTrust.trustLastRefused(activity)
            message =
                activity.getString(
                    if (sha != null) R.string.aa_cert_trust_saved else R.string.aa_cert_trust_no_refusal,
                )
            refresh()
        }
    }

    fun refresh() {
        val aa = LinkRouter.current == LinkProtocol.AA
        activity.findViewById<View>(R.id.displayCard).visibility = if (aa) View.GONE else View.VISIBLE
        panel.visibility = if (aa) View.VISIBLE else View.GONE
        amap.isChecked = DisplayPrefs.amapNaviSource(activity)
        activity.findViewById<SwitchCompat>(R.id.switchAmapNaviSource).isChecked = DisplayPrefs.amapNaviSource(activity)
        trustSwitch.isChecked = AapHeadUnitTrust.enabled(activity)
        trustStatus.text =
            if (!AapHeadUnitTrust.enabled(activity)) {
                activity.getString(R.string.aa_cert_trust_status_none)
            } else {
                val trusted = AapHeadUnitTrust.trusted(activity)
                val last = AapHeadUnitTrust.lastRefused(activity)
                val suffix =
                    if (last == null) "" else activity.getString(R.string.aa_cert_trust_last_refused, last.take(12))
                if (trusted.isEmpty()) {
                    activity.getString(R.string.aa_cert_trust_status_empty)
                } else {
                    activity.getString(R.string.aa_cert_trust_status, trusted.size, suffix)
                }
            }
        if (!aa || busy) return
        val current = PhoneCertStore.status(activity)
        status.text = message ?: if (current.hasCarService) {
            activity.getString(R.string.aa_cert_current, PhoneCertStore.formatDate(current.notAfter))
        } else {
            activity.getString(R.string.aa_cert_self_signed)
        }
    }

    fun close() {
        closed = true
        dialog?.dismiss()
        dialog = null
    }

    private fun download() {
        if (busy) return
        busy = true
        update.isEnabled = false
        status.setText(R.string.aa_cert_downloading)
        Bg.run("aa-certificate-download") {
            val result = runCatching { CertificateDownload.fetch() }
            activity.runOnUiThread {
                if (closed || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                busy = false
                update.isEnabled = true
                result.fold(
                    onSuccess = { candidate -> confirm(candidate) },
                    onFailure = {
                        message = activity.getString(R.string.aa_cert_failed, it.localizedMessage ?: "校验失败")
                        refresh()
                    },
                )
            }
        }
    }

    private fun confirm(candidate: CertificateDownload.Candidate) {
        if (LinkRouter.current != LinkProtocol.AA) {
            message = activity.getString(R.string.aa_cert_cancelled)
            return
        }
        val current = PhoneCertStore.status(activity)
        if (current.notAfter?.let { !candidate.certificate.notAfter.after(it) } == true) {
            message = activity.getString(R.string.aa_cert_no_newer)
            refresh()
            return
        }
        status.setText(R.string.aa_cert_verified)
        dialog =
            DarkMessageDialog.show(
                activity,
                activity.getString(R.string.aa_cert_confirm_title),
                activity.getString(
                    R.string.aa_cert_confirm_message,
                    current.notAfter?.let { PhoneCertStore.formatDate(it) } ?: activity.getString(R.string.aa_cert_none),
                    PhoneCertStore.formatDate(candidate.certificate.notBefore),
                    PhoneCertStore.formatDate(candidate.certificate.notAfter),
                    candidate.fingerprint,
                ),
                listOf(
                    DarkMessageDialog.Action(activity.getString(R.string.aa_cert_cancel)) {
                        message = activity.getString(R.string.aa_cert_cancelled)
                        refresh()
                    },
                    DarkMessageDialog.Action(activity.getString(R.string.aa_cert_replace), DarkMessageDialog.Emphasis.PRIMARY) {
                        save(candidate)
                    },
                ),
                onCancel = {
                    message = activity.getString(R.string.aa_cert_cancelled)
                    refresh()
                },
            )
        dialog?.setOnDismissListener { dialog = null }
    }

    private fun save(candidate: CertificateDownload.Candidate) {
        if (closed || LinkRouter.current != LinkProtocol.AA) return
        busy = true
        update.isEnabled = false
        status.setText(R.string.aa_cert_saving)
        val app = activity.applicationContext
        Bg.run("aa-certificate-save") {
            val result = runCatching { PhoneCertStore.replaceDownloaded(app, candidate) }
            activity.runOnUiThread {
                if (closed || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                busy = false
                update.isEnabled = true
                message =
                    result.fold(
                        onSuccess = {
                            activity.getString(R.string.aa_cert_saved, PhoneCertStore.formatDate(candidate.certificate.notAfter))
                        },
                        onFailure = { activity.getString(R.string.aa_cert_failed, it.localizedMessage ?: "保存失败") },
                    )
                refresh()
            }
        }
    }
}
