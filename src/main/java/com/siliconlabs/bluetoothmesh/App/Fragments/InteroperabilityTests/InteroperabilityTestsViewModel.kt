/*
 * Copyright © 2022 Silicon Labs, http://www.silabs.com. All rights reserved.
 */

package com.siliconlabs.bluetoothmesh.App.Fragments.InteroperabilityTests

import android.annotation.SuppressLint
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.siliconlab.bluetoothmesh.adk.BluetoothMesh
import com.siliconlab.bluetoothmesh.adk.configuration.BluetoothMeshConfiguration
import com.siliconlab.bluetoothmesh.adk.onFailure
import com.siliconlab.bluetoothmesh.adk.onSuccess
import com.siliconlabs.bluetoothmesh.App.Fragments.Common.ExportDataProvider
import com.siliconlabs.bluetoothmesh.App.Logic.InteroperabilityTests.IOPTestIdentity
import com.siliconlabs.bluetoothmesh.App.Logic.InteroperabilityTests.IOPTestSuite
import com.siliconlabs.bluetoothmesh.App.Logic.InteroperabilityTests.Procedures.AddingNodeProcedure
import com.siliconlabs.bluetoothmesh.App.Logic.InteroperabilityTests.Procedures.Provisioning.ProvisioningFriendNodeProcedure
import com.siliconlabs.bluetoothmesh.App.Logic.InteroperabilityTests.Procedures.Provisioning.ProvisioningLpnNodeProcedure
import com.siliconlabs.bluetoothmesh.App.MeshApplication
import com.siliconlabs.bluetoothmesh.App.Models.MeshNetworkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.tinylog.kotlin.Logger
import java.io.IOException
import java.io.InputStream

class InteroperabilityTestsViewModel : ViewModel() {
    private lateinit var suite: IOPTestSuite
    private lateinit var suiteStateObservation: Job
    private var suiteExecution: Job? = null

    private val _suiteState: MutableStateFlow<IOPTestSuite.State> =
        MutableStateFlow(IOPTestSuite.State.Ready)
    val suiteState: StateFlow<IOPTestSuite.State> = _suiteState.asStateFlow()

    private val _testsState = MutableStateFlow<List<IOPTestItemUiState>>(emptyList())
    val testsState: StateFlow<List<IOPTestItemUiState>> = _testsState.asStateFlow()

    private val _onProvidedOutputOOBValue: MutableStateFlow<((Int) -> Unit)?> =
        MutableStateFlow(null)
    val onProvidedOutputOOBValue: StateFlow<((Int) -> Unit)?> =
        _onProvidedOutputOOBValue.asStateFlow()

    private val _inputOOBValueToDisplay: MutableStateFlow<Int?> = MutableStateFlow(null)
    val inputOOBValueToDisplay: StateFlow<Int?> = _inputOOBValueToDisplay.asStateFlow()

    init {
        initializeSuite()
    }

    private fun initializeSuite() {
        suite = IOPTestSuite()
        suiteStateObservation = viewModelScope.launch {
            launch { observeSuiteState() }
            launch { observeTestsState() }
            launch { observeStateOfProvisioningTestWithOutputOOB() }
            launch { observeStateOfProvisioningTestWithInputOOB() }
        }
    }

    fun startExecution() {
        check(suite.state.value !is IOPTestSuite.State.InProgress)
        replaceMeshNetworkStructure()
        replaceSuiteIfFinished()
        suiteExecution = viewModelScope.launch { suite.execute() }
    }

    private fun replaceMeshNetworkStructure() {
        BluetoothMesh.replaceStructure()
    }

    private fun replaceSuiteIfFinished() {
        if (suite.state.value != IOPTestSuite.State.Finished) return
        suiteStateObservation.cancel()
        initializeSuite()
    }

    private suspend fun observeSuiteState() {
        suite.state.collect { state -> _suiteState.value = state }
    }

    private suspend fun observeTestsState() {
        suite.testsState.collect { testsState ->
            _testsState.update { testsState.map { IOPTestItemUiState(it.key, it.value) } }
        }
    }

    private suspend fun observeStateOfProvisioningTestWithOutputOOB() {
        suite.testsState.map {
            setOfNotNull(
                (it[IOPTestIdentity.ProvisioningFriendNode] as? ProvisioningFriendNodeProcedure.WaitingForUserAction)?.onProvidedOutputOOBValue,
                (it[IOPTestIdentity.AddNodeToNetwork] as? AddingNodeProcedure.WaitingForUserAction)?.onProvidedOutputOOBValue
            ).singleOrNull()
        }.collect { callback ->
            _onProvidedOutputOOBValue.update { callback }
        }
    }

    private suspend fun observeStateOfProvisioningTestWithInputOOB() {
        suite.testsState.map {
            (it[IOPTestIdentity.ProvisioningLpnNode] as? ProvisioningLpnNodeProcedure.WaitingForUserAction)?.inputOOBValueToDisplay
        }.collect { value ->
            _inputOOBValueToDisplay.update { value }
        }
    }

    fun stopExecution() {
        suiteExecution?.cancel(CancellationException("Stopped by user"))
    }

    val provider = object : ExportDataProvider {
        override val data: InputStream get() = suite.getReport().generate().byteInputStream()
        override val mimeType: String get() = "text/plain"
        override val defaultName: String get() = suite.getReport().getLogFilename()
    }

    @SuppressLint("VisibleForTests")
    private fun BluetoothMesh.replaceStructure() {
        viewModelScope.launch {
            try {
                clearDB().onSuccess {
                    initialize(MeshApplication.appContext, BluetoothMeshConfiguration())
                        .onSuccess {
                            MeshNetworkManager.createDefaultStructure()
                        }.onFailure { exception ->
                            Logger.error { "Failed to initialize mesh: ${exception}" }
                            try {
                                initLibrary()
                            } catch (e: Exception) {
                                Logger.error { "Failed to initialize mesh: ${exception}" }
                            }
                        }
                }.onFailure { exception ->
                    Logger.error { "Failed to clear database: ${exception}" }
                }
            } catch (e: IOException) {
                Logger.error(e) { "Database error: ${e.message}" }
            } catch (e: IllegalStateException) {
                Logger.error(e) { "Mesh initialization error: ${e.message}" }
            } catch (e: Exception) {
                Logger.error(e) { "An unexpected error occurred: ${e.message}" }
            }
        }
    }



    companion object {

        private fun createSubnet() {
            val subnets = BluetoothMesh.network.subnets
            if (subnets.isEmpty()) BluetoothMesh.network.createSubnet()
            else subnets.first()

            createGroup()
        }

        private fun createGroup() {
            val groups = BluetoothMesh.network.groups
            if (groups.isEmpty()) {
                BluetoothMesh.network.createGroup()
            }

            createAppKey()
        }

        private fun createAppKey() {
            val appKeys = BluetoothMesh.network.subnets.first().appKeys
            if (appKeys.isEmpty()) {
                BluetoothMesh.network.subnets.first().createAppKey()
            }
        }
    }
}
