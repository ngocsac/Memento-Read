package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.backup.LocalBackupManager
import com.example.data.local.MementoDatabase
import com.example.data.repository.OfflineBookRepository
import com.example.data.storage.LocalPageImageStorage
import com.example.data.storage.SharedPreferencesScannerPreferences
import com.example.ui.MementoApp
import com.example.ui.theme.MementoReadTheme
import com.example.ui.viewmodel.MementoViewModel
import com.example.ui.viewmodel.MementoViewModelFactory

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val database = MementoDatabase.getInstance(applicationContext)
        val repository = OfflineBookRepository(database)
        val pageStorage = LocalPageImageStorage(applicationContext)
        val scannerPreferences = SharedPreferencesScannerPreferences(applicationContext)
        val backupManager = LocalBackupManager(applicationContext, scannerPreferences)
        val viewModelFactory = MementoViewModelFactory(
            repository = repository,
            pageStorage = pageStorage,
            scannerPreferences = scannerPreferences,
            backupManager = backupManager
        )

        setContent {
            MementoReadTheme {
                val mementoViewModel: MementoViewModel = viewModel(factory = viewModelFactory)
                MementoApp(
                    viewModel = mementoViewModel,
                    pageStorage = pageStorage,
                    onRestoreCompleted = { recreate() }
                )
            }
        }
    }
}
