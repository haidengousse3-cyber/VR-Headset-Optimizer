package com.questoptimizer.core.device

import android.os.Build
import com.questoptimizer.contract.QuestModel
import java.util.Locale

object QuestModelDetector {
    fun detect(device: String = Build.DEVICE): QuestModel = when (device.lowercase(Locale.ROOT)) {
        "hollywood" -> QuestModel.QUEST_2
        "eureka" -> QuestModel.QUEST_3
        "panther" -> QuestModel.QUEST_3S
        else -> QuestModel.UNKNOWN
    }
}
