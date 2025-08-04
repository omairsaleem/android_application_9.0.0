/*
 * Copyright © 2019 Silicon Labs, http://www.silabs.com. All rights reserved.
 */

package com.siliconlabs.bluetoothmesh.App

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.siliconlab.bluetoothmesh.adk.BluetoothMesh
import com.siliconlab.bluetoothmesh.adk.configuration.BluetoothMeshConfiguration
import com.siliconlab.bluetoothmesh.adk.configuration.BluetoothMeshConfigurationLimits
import com.siliconlab.bluetoothmesh.adk.configuration_control.sequence_number.SequenceNumber
import com.siliconlab.bluetoothmesh.adk.errors.BluetoothMeshInitializationError
import com.siliconlab.bluetoothmesh.adk.model_control.LocalModelTransmission
import com.siliconlab.bluetoothmesh.adk.onFailure
import com.siliconlabs.bluetoothmesh.App.Database.DeviceFunctionalityDb
import com.siliconlabs.bluetoothmesh.App.Models.MeshNetworkManager
import com.siliconlabs.bluetoothmesh.App.Utils.FileLogger
import com.siliconlabs.bluetoothmesh.App.Utils.logExportImport
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.tinylog.kotlin.Logger

@HiltAndroidApp
class MeshApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        FileLogger.setup(applicationContext)
        appContext = applicationContext

        // Use ProcessLifecycleOwner to tie coroutine to application's process lifecycle
        ProcessLifecycleOwner.get().lifecycleScope.launch {
            initializeMesh()
        }
    }

    private fun initializeMesh() {
        println("initializeMesh is called")
        try {
            BluetoothMesh.initialize(applicationContext, configuration).onFailure { error ->
                if (error is BluetoothMeshInitializationError.DatabaseCorrupted) {
                    println("----***********************-------")
                    println("----***********************-------")
                    println("----***********************-------")
                    BluetoothMesh.deinitialize().onFailure { deinitError ->
                        Logger.error { deinitError.toString() }
                        return@onFailure // Return from onFailure block
                    }
                    BluetoothMesh.initialize(applicationContext, configuration).onFailure { initError ->
                        Logger.error { initError.toString() }
                        return@onFailure // Return from onFailure block
                    }
                } else {
                    Logger.error { error.toString() }
                    return@onFailure // Return from onFailure block
                }
            }
            Log.i(logExportImport, "set provisioner (unicast) address at app startup to $provisionerAddress")

            //Uncomment below code to set sequence number to a specific value when app starts up
            /*val sqN1 = 8065932 + 1000
            Log.i(logExportImport, "1. about to set sequence number to ${sqN1} after importing json data")
            val outcome = SequenceNumber.setValue(sqN1)
            Log.i(logExportImport, "1. setting sequence number to ${sqN1} -> ${outcome}")*/

            val currentSequenceNumber = SequenceNumber.getValue()
            Log.i(logExportImport, "sequence number in sdk at app startup = $currentSequenceNumber")

            LocalModelTransmission.setPduMaxSize(CURRENTLY_SUPPORTED_EFR_MAXIMUM_NETWORK_PDU_SIZE)
            if (DeviceFunctionalityDb.isFirstTimeLaunch()) {
                MeshNetworkManager.createDefaultStructure()
            }
        }
        catch (e: Exception) {
            Log.e(logExportImport, "An unexpected error occurred during mesh initialization: ${e.message}")
        }
    }

    companion object {
        lateinit var appContext: Context
            @VisibleForTesting
            internal set

        val provisionerAddress = 8193  // Device 1 -> Samsung S6 Lite tablet

        private const val CURRENTLY_SUPPORTED_EFR_MAXIMUM_NETWORK_PDU_SIZE = 227
        val configuration = BluetoothMeshConfiguration(
            setOf(),
            BluetoothMeshConfigurationLimits(),
            0,
            provisionerAddress)


        //Vendor Model initialization
        //val configuration = BluetoothMeshConfiguration(provisionerVendorModels = VendorModelHelper().getSupportedVendorModelsList())

        val mainScope = MainScope()
    }
}