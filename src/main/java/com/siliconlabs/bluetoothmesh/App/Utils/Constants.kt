/*
 * Copyright © 2023 Silicon Labs, http://www.silabs.com. All rights reserved.
 */

package com.siliconlabs.bluetoothmesh.App.Utils

import android.util.Log
import com.siliconlab.bluetoothmesh.adk.Outcome
import com.siliconlab.bluetoothmesh.adk.configuration_control.sequence_number.SequenceNumber
import com.siliconlab.bluetoothmesh.adk.errors.StackError

const val defaultTimeout = 2000L
const val responseTimeout = "Response timeout."
const val logExportImport = "export_import_test"

class Logs {
    companion object {
        var currentSequenceNumber: Int = 0

        fun getSequenceNumber(): Int
        {
            val outcome: Outcome<Int, StackError> = com.siliconlab.bluetoothmesh.adk.configuration_control.sequence_number.SequenceNumber.getValue()
            var sq = 0
            if(outcome.toString().contains("Success"))
            {
                sq = outcome.toString().split(":")[1].trim().toInt()
                val msg = "current sequence number = ${sq}, remaining sequence no quantity = ${SequenceNumber.remainingSequenceNumbersQuantity}"
                Log.i(logExportImport,msg)
            }
            else
            {
                Log.i(logExportImport, "unable to obtain sequence number, current sequence number = $currentSequenceNumber")
            }
            return sq
        }
    }
}