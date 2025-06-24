/*
 * Copyright © 2022 Silicon Labs, http://www.silabs.com. All rights reserved.
 */

package com.siliconlabs.bluetoothmesh.App.Fragments.Standalone

import android.app.AlertDialog
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.launch
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import by.kirich1409.viewbindingdelegate.viewBinding
import com.siliconlab.bluetoothmesh.adk.BluetoothMesh
import com.siliconlab.bluetoothmesh.adk.data_model.node.Node
import com.siliconlab.bluetoothmesh.adk.functionality_control.standaloneupdater.Firmware
import com.siliconlab.bluetoothmesh.adk.functionality_control.standaloneupdater.Phase
import com.siliconlab.bluetoothmesh.adk.functionality_control.standaloneupdater.Phase.*
import com.siliconlabs.bluetoothmesh.App.Dialogs.DisconnectionDialog
import com.siliconlabs.bluetoothmesh.App.Fragments.Scanner.ScannerFragment
import com.siliconlabs.bluetoothmesh.App.Fragments.withMeshNavArg
import com.siliconlabs.bluetoothmesh.App.Logic.AdvertisementExtensionHelper
import com.siliconlabs.bluetoothmesh.App.Logic.ConnectionState
import com.siliconlabs.bluetoothmesh.App.Models.AppState
import com.siliconlabs.bluetoothmesh.App.Models.MeshNetworkManager
import com.siliconlabs.bluetoothmesh.App.Navigation.toNavArg
import com.siliconlabs.bluetoothmesh.App.Utils.ActivityResultContractsExt
import com.siliconlabs.bluetoothmesh.App.Utils.Message
import com.siliconlabs.bluetoothmesh.App.Utils.TarGzip.TarGzipFirmwareFactory
import com.siliconlabs.bluetoothmesh.App.Utils.apiExtensions.formattedFirmwareId
import com.siliconlabs.bluetoothmesh.App.Utils.extensions.collectMessages
import com.siliconlabs.bluetoothmesh.App.Utils.extensions.getFileName
import com.siliconlabs.bluetoothmesh.App.Utils.extensions.launchAndRepeatWhenResumed
import com.siliconlabs.bluetoothmesh.App.Utils.extensions.requireMainActivity
import com.siliconlabs.bluetoothmesh.App.Utils.extensions.showErrorDialog
import com.siliconlabs.bluetoothmesh.App.Views.CustomAlertDialogBuilder
import com.siliconlabs.bluetoothmesh.App.Views.MeshToast
import com.siliconlabs.bluetoothmesh.App.Views.showOnce
import com.siliconlabs.bluetoothmesh.R
import com.siliconlabs.bluetoothmesh.databinding.DialogLoadingBinding
import com.siliconlabs.bluetoothmesh.databinding.FragmentStandaloneUpdaterBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.tinylog.kotlin.Logger

@AndroidEntryPoint
class StandaloneUpdaterFragment
@Deprecated(
    "use newInstance(Node)",
    replaceWith = ReplaceWith("StandaloneUpdaterFragment.newInstance(distributorNode)")
)
constructor() : Fragment(R.layout.fragment_standalone_updater)
{
    companion object {
        const val NODE_RECONNECT_DELAY = 5000L
        const val METADATA_STATUS_RE_PROVISION = 3
        const val METADATA_STATUS_DCD_UPDATE = 2
        const val METADATA_STATUS_SUCCESS_0 = 0
        const val METADATA_STATUS_SUCCESS_1 = 1
        const val METADATA_STATUS_UNKNOWN = -1
        fun newInstance(distributor: Node) =
            @Suppress("DEPRECATION")
            StandaloneUpdaterFragment().withMeshNavArg(distributor.toNavArg())
    }

    private val selectFile =
        registerForActivityResult(ActivityResultContractsExt.GzipFilePickerContract()) { result ->
            result?.onSuccess {
                viewModel.setSelectedFirmware(it)
            }?.onFailure {
                showProcessSelectedFileError()
            }
        }

    private val layout by viewBinding(FragmentStandaloneUpdaterBinding::bind)
    private val viewModel: StandaloneUpdaterViewModel by viewModels()

    private val progressSection = StandaloneUpdaterProgressSection()

    private val disconnectionDialog = DisconnectionDialog {
        exitStandaloneView()
    }
    private lateinit var loadingDialogLayout: DialogLoadingBinding
    private var loadingDialog: androidx.appcompat.app.AlertDialog? = null
    private fun exitStandaloneView() {
        requireMainActivity().popWholeBackStack()
    }
    private fun exitToFirmwareScreen(){
        //FOR META DATA STATUS 0 OR FOR META DATA STATUS 1
        //This will navigate to the main screen
        viewModel.lastKnownMetadataStatus = METADATA_STATUS_UNKNOWN
        requireMainActivity().popWholeBackStack()
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        loadingDialogLayout = DialogLoadingBinding.inflate(layoutInflater)
        setUpBackListener()
        setUpToolbar()
        collectMessages(viewModel)
        setUpNetworkState()
        setUpUpdateButton()
        setUpFirmwareSelection()
        setUpProgressDisplay()
        setupAdvertisementExtensionSwitch()
        collectErrorMessagesForMetaDataStatus02()
    }

    private fun collectErrorMessagesForMetaDataStatus02() {
        lifecycleScope.launchWhenStarted {
            viewModel.errorDialogFlow.collect { message ->
                //show error dialog for metaDataStatus 03
                showErrorDialog(
                    Message.error(R.string.meta_data_status_2),
                    defaultTitle = getString(R.string.error)
                )
            }
        }
    }

    private fun setUpBackListener() {
        requireActivity()
            .onBackPressedDispatcher
            .addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when (viewModel.currentUpdatePhase) {
                        Idle, Completed, Failed -> {
                            navigateBackToConfigurationView()
                        }
                        else -> {
                            showCancelUpdateDialog()
                        }
                    }
                }
            })
    }

    private fun setUpToolbar() {
        requireMainActivity().setActionBar(viewModel.node.name)
    }

    private fun setUpNetworkState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.networkConnectionState.collect {
                layout.tvReconnectingState.isVisible = it == ConnectionState.CONNECTING
                if (it == ConnectionState.DISCONNECTED) {
                    when {
                        viewModel.lastKnownMetadataStatus == METADATA_STATUS_DCD_UPDATE -> {
                            handleNodeReconnection()
                        }
                        viewModel.isDeviceReProvisionedForStatus2 -> {
                            handleNodeReconnection()
                        }
                        viewModel.lastKnownMetadataStatus == METADATA_STATUS_RE_PROVISION -> {
                            Logger.debug { "No Re-provisioning  - Showing disconnection Dialog." }
                            //dismiss the dialog
                        }
                        viewModel.lastKnownMetadataStatus == METADATA_STATUS_SUCCESS_0 || viewModel.lastKnownMetadataStatus == METADATA_STATUS_SUCCESS_1 -> {
                            Logger.debug { "Disconnected Status 0  - Do not show the Dialog." }
                            //dismiss the dialog
                            handleNodeReconnection()
                        }
                        else -> {
                            Logger.debug { "Re-provisioning active - Skipping disconnection Dialog." }
                            if(isAdded && !childFragmentManager.isStateSaved){
                                disconnectionDialog.showOnce(childFragmentManager)
                            }
                        }
                    }
                }
                else if(it == ConnectionState.CONNECTED){
                    when {
                        viewModel.lastKnownMetadataStatus == METADATA_STATUS_DCD_UPDATE -> {
                            Logger.debug { "with in the connected Status 2. Now looking for to refresh" }
                            handleDcdUpdate()
                        }
                        viewModel.isDeviceReProvisionedForStatus2 -> {
                            //Here we can override the page0 and do override the node;
                            viewModel.refreshPage0DcdAndOverrideNode(viewModel.node,
                                onSuccess = {
                                    viewModel.lastKnownMetadataStatus = METADATA_STATUS_UNKNOWN
                                    hideLoading()
                                    AppState.isDCDRefreshedSuccessFully = true
                                    viewModel.isDeviceReProvisionedForStatus2 = false
                                    Log.d("StandaloneUpdaterFragment", "Page 0 DCD refreshed and node overridden successfully.")
                                    navigateBackToConfigurationView()
                                    //MeshToast.show(requireContext(), getString(R.string.dcd_refresh_success))
                                },
                                onFailure = { error ->
                                    Log.e("StandaloneUpdaterFragment", "Failed to refresh Page 0 DCD: $error")
                                }
                            )
                        }
                        viewModel.lastKnownMetadataStatus == METADATA_STATUS_SUCCESS_0 || viewModel.lastKnownMetadataStatus == METADATA_STATUS_SUCCESS_1 -> {
                            Logger.debug { "with in the connected Status ${viewModel.lastKnownMetadataStatus}. Now looking for navigating back" }
                            exitToFirmwareScreen()
                        }
                    }
                }
                else if (disconnectionDialog.isAdded) {
                    disconnectionDialog.dismiss()
                }
            }
        }
    }

    private fun handleNodeReconnection() {
        lifecycleScope.launch {
            delay(NODE_RECONNECT_DELAY)
            val connectedNode = viewModel.networkConnectionLogic.getCurrentlyConnectedNode()
            val isSameNode = connectedNode?.uuid == viewModel.node.uuid
            if (!isSameNode) {
                Logger.debug { "Auto-reconnect failed. Triggering manual reconnect." }
                //dismiss the dialog
                Logger.debug { "DCD update was in progress - Skipping disconnection Dialog." }
                viewModel.connectToFirstAvailableSubnetWithRetry(onSuccess = {
                    Logger.debug { "Connected to the first available subnet." }
                }, onFailure = {
                    Logger.debug { "Failed to connect to the first available subnet." }
                    lifecycleScope.launch {
                        MeshNetworkManager.createDefaultStructure()
                    }
                })
            } else {
                Logger.debug { "Already reconnected to correct node. Proceeding with DCD refresh." }
            }
        }
    }

    private fun setUpUpdateButton() {
        layout.buttonUpdate.setOnClickListener {
            when (viewModel.currentUpdatePhase) {
                Completed, Failed -> navigateBackToConfigurationView()
                // possible to use stopUpdate to clear the error and try again
                //Failed -> viewModel.stopUpdate()
                Idle, Cancelling -> viewModel.startUpdate()
                else -> viewModel.stopUpdate()  //showCancelUpdateDialog()
            }
        }

        viewLifecycleOwner.launchAndRepeatWhenResumed {
            viewModel.isStartFirmwareUpdateButtonEnabled.collect {
                layout.buttonUpdate.isEnabled = it
            }
        }

        viewLifecycleOwner.launchAndRepeatWhenResumed {
            viewModel.updatePhase.collect {
                layout.buttonUpdate.text = when (it.first) {
                    Completed -> "Done"
                    Cancelling -> "Cancelling"
                    Idle -> "Upload and apply"
                    Failed -> "Back"
                    else -> "Cancel"
                }
            }
        }
    }

    private fun setUpFirmwareSelection() {
        layout.tvFirmwareVersion.text =
            viewModel.node.deviceCompositionData?.formattedFirmwareId()

        layout.wrapperFirmwarePicker.setOnClickListener {
            selectFile.launch()
        }

        viewLifecycleOwner.launchAndRepeatWhenResumed {
            viewModel.firmwareUri.collectLatest {
                layout.apply {
                    if (it == null)
                        tvFirmwareName.setText(R.string.standalone_pick_a_file)
                    else
                        tvFirmwareName.text = requireContext().getFileName(it)
                }
            }
        }

        viewLifecycleOwner.launchAndRepeatWhenResumed {
            viewModel.updatePhase.collectLatest {
                layout.wrapperFirmwarePicker.isEnabled = it.first == Idle
            }
        }

        lifecycleScope.launch {
            viewModel.metaDataStatusCode.collect {
                when(it.metaDataStatus){
                    METADATA_STATUS_RE_PROVISION->{
                        showMetaDataStatusAlertStatus03(it.metafirmware)
                    }
                    METADATA_STATUS_DCD_UPDATE, METADATA_STATUS_SUCCESS_1, METADATA_STATUS_SUCCESS_0 -> {
                        lifecycleScope.launch {
                            viewModel.performFirmwareUpdate(it.metafirmware)
                        }
                    }
                }
            }
        }
    }

    private fun handleDcdRefreshSuccess() {
        //DO NOT HANDLE DCD REFRESH SUCCESS HERE
    }

    private fun handleDcdRefreshFailure(error: String) {
        hideLoading()
        Log.e("StandaloneUpdaterFragment", "DCD refresh failed: $error")
        MeshToast.show(requireContext(), getString(R.string.dcd_refresh_failure, error))
    }

    private fun setUpProgressDisplay() {
        viewLifecycleOwner.launchAndRepeatWhenResumed {
            combine(viewModel.firmwareState, viewModel.updatePhase) { firmwareState, updatePhase ->
                Logger.debug { "Got $updatePhase, fw: $firmwareState" }
                // no progress (from Progress) or firmwareId (from Success) to display in spec,
                // so no sealed class switch just display errors...
                if (firmwareState is TarGzipFirmwareFactory.Output.Failure) {
                    showErrorText(firmwareState.error.message)
                } else
                    showErrorText(null)

                updatePhase
            }.distinctUntilChanged().collect {
                updateProgressSection(it.first, it.second, viewModel.previousUpdatePhase)
            }
        }
    }

    private fun setupAdvertisementExtensionSwitch() {
        layout.switchUseAdvertisementExtension.apply {
            if (viewModel.supportsAdvertisementExtension) {
                setOnCheckedChangeListener { _, isChecked ->
                    viewModel.useAdvertisementExtension = isChecked
                }
                isVisible = true
            } else
                isVisible = false
        }
    }

    private fun showErrorText(message: String?) {
        layout.apply {
            val showError = !message.isNullOrEmpty()
            groupErrorDisplay.isVisible = showError
            tvError.text = if (showError) message else ""
        }
    }

    private fun updateProgressSection(currentPhase: Phase, progress: Double, previousPhase: Phase) {
        val (uploadText, verificationText, applyingText) = progressSection.getColoredTexts(
            currentPhase,
            previousPhase,
            progress
        )
        layout.apply {
            tvUploadProgress.apply {
                text = uploadText.text
                setTextColor(uploadText.color)
            }
            tvVerificationProgress.apply {
                text = verificationText.text
                setTextColor(verificationText.color)
            }
            tvApplyingProgress.apply {
                text = applyingText.text
                setTextColor(applyingText.color)
                if (currentPhase == Completed) {
                    when (viewModel.lastKnownMetadataStatus) {
                        METADATA_STATUS_RE_PROVISION -> {
                            Logger.debug { "UpdateProgressSection :MetaData was 03 Triggering re-provisioning" }
                            viewModel.lastKnownMetadataStatus = METADATA_STATUS_UNKNOWN
                            Logger.debug { "Initiate Re-Provisioning Flow From Here....." }
                            initReprovisioningFlow()
                        }
                        METADATA_STATUS_DCD_UPDATE -> {
                            Logger.debug { "UpdateProgressSection :MetaData was 02 Triggering DCD update" }
                            handleDcdUpdate()
                        }
                        METADATA_STATUS_SUCCESS_0 -> {
                            Logger.debug { "UpdateProgressSection :MetaData was 00 Triggering DCD update" }
                            exitToFirmwareScreen()
                        }
                        METADATA_STATUS_SUCCESS_1 -> {
                            Logger.debug { "UpdateProgressSection :MetaData was 01 Triggering DCD update" }
                            exitToFirmwareScreen()
                        }
                        else -> {
                            Logger.debug { "UpdateProgressSection :MetaData was $currentPhase" }
                            // Do nothing
                        }
                    }
                }
            }
        }

    }
    private fun handleDcdUpdate() {
        showLoading(getString(R.string.please_wait))
        viewModel.refreshDcdForNode(
            node = viewModel.node,
            onSuccess = { handleDcdRefreshSuccess() },
            onFailure = { error -> handleDcdRefreshFailure(error) }
        )
    }
    private fun initReprovisioningFlow() {
        viewLifecycleOwner.lifecycleScope.launch {

            viewModel.deleteDeviceCompletely(viewModel.node)
            val stillNodeExits =
                BluetoothMesh.network.nodes.any { it.uuid == viewModel.node.uuid }
            if (!stillNodeExits) {
                Logger.debug("Node successfully removed from LocalStructure!!!")
            } else {
                Logger.debug { "Node still present in local structure!!!" }
            }
            showLoading("Please Wait...")
            handleReprovFlow()
        }
    }

    private suspend fun handleReprovFlow() = withContext(Dispatchers.IO) {
        // Perform all blocking operations inside IO context directly

        val checkIfNodeIsAdvertisingSetCallback =
            AdvertisementExtensionHelper.fetchRemoteNodeConfiguration()
        val ifNodeConnectedAsProxyCallback = viewModel.node.connectedAsProxy
        val isConnectedToProxyDevice = isConnectedToProxyDevice()

        Log.e(
            "fetchRemoteNodeConfiguration:",
            "${checkIfNodeIsAdvertisingSetCallback?.status?.name}"
        )
        Log.e("ifNodeConnectedAsProxyCallback", "$ifNodeConnectedAsProxyCallback")
        Log.e("isConnectedToProxyDevice", "$isConnectedToProxyDevice")

        // Switch back to Main thread before navigating
        withContext(Dispatchers.Main) {
            if (checkIfNodeIsAdvertisingSetCallback == null &&
                !ifNodeConnectedAsProxyCallback &&
                !isConnectedToProxyDevice
            ) {
                hideLoading()
                val uuid = viewModel.node.uuid
                requireMainActivity().showFragment(
                    ScannerFragment.newDirectInstance(
                        isReprovisioning = true,
                        expectedDeviceUuid = uuid
                    ),
                    addToBackStack = false,
                    fragmentName = "ScannerAfterReprovision"
                )
            } else {
                hideLoading()
            }
        }
    }

    private fun isConnectedToProxyDevice(): Boolean {
        val connectedNode = viewModel.networkConnectionLogic.getCurrentlyConnectedNode()
        return connectedNode?.let { it == viewModel.node } ?: false
    }
    private fun navigateBackToConfigurationView() {
        requireActivity().supportFragmentManager.popBackStack()
    }

    private fun showCancelUpdateDialog() {
        AlertDialog.Builder(requireContext()).run {
            setMessage(this@StandaloneUpdaterFragment.getString(R.string.standalone_cancellation_message))
            setPositiveButton(R.string.dialog_yes) { _, _ ->
                viewModel.stopUpdate()
                navigateBackToConfigurationView()
            }
            setNegativeButton(R.string.dialog_no, null)
            show()
        }
    }

    private fun showProcessSelectedFileError() {
        showErrorText(getString(R.string.error_process_selected_file))
    }

    private fun showMetaDataStatusAlertStatus03(firmware: Firmware) {
        AlertDialog.Builder(requireContext()).run {
            setTitle(this@StandaloneUpdaterFragment.getString(R.string.meta_data_3_title))
            setMessage(this@StandaloneUpdaterFragment.getString(R.string.metadata_status_3))
            setPositiveButton(R.string.dialog_positive_ok) { _, _ ->
                lifecycleScope.launch {
                    viewModel.performFirmwareUpdate(firmware)
                }
            }
            setNegativeButton(getString(R.string.dialog_negative_cancel)){dialog,_ ->
                dialog.dismiss()
                viewModel.stopUpdate()
            }
            show()
        }
    }


    private fun showLoading(message: String) {
        activity?.runOnUiThread {
            if (loadingDialog?.isShowing == true) {
                updateLoadingMessage(message)
                return@runOnUiThread
            }

            // Remove from any previous parent to avoid IllegalStateException
            loadingDialogLayout.root.parent?.let { (it as? ViewGroup)?.removeView(loadingDialogLayout.root) }

            val builder = CustomAlertDialogBuilder(requireContext()).apply {
                setView(loadingDialogLayout.root)
                setCancelable(false)
            }

            loadingDialog = builder.create().apply {
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                show()
            }

            updateLoadingMessage(message)
        }
    }

    private fun hideLoading() {
        activity?.runOnUiThread {
            loadingDialog?.dismiss()
            loadingDialog = null
        }
    }

    private fun updateLoadingMessage(message: String) {
        loadingDialogLayout.loadingText.text = message
        loadingDialogLayout.loadingIcon.visibility = View.VISIBLE
    }
}