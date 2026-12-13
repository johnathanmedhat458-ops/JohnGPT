package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.ai.GeminiStudyEngine
import com.example.data.local.PdfIndexDatabase
import com.example.data.local.SettingsRepository
import com.example.data.model.ThemePreference
import com.example.data.pdf.GoogleDriveImporter
import com.example.data.pdf.PdfEngine
import com.example.data.pdf.StudyNotesPdfExporter
import com.example.data.remote.StudyRepository
import com.example.security.configureAppCheck
import com.example.ui.JohnGptApp
import com.example.ui.StudyViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.signOut
import com.example.ui.theme.JohnGptTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Mandatory: Configure Firebase App Check synchronously before any Firebase AI / Firestore usage.
        configureAppCheck(this, intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        setContent {
            val appContext = applicationContext
            val settingsRepository = remember(appContext) { SettingsRepository(appContext) }
            val themePreference by settingsRepository.themePreference
                .collectAsStateWithLifecycle(initialValue = ThemePreference.LIGHT)

            val isDark = when (themePreference) {
                ThemePreference.LIGHT -> false
                ThemePreference.DARK -> true
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
            }
            LaunchedEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                )
            }

            var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
            DisposableEffect(Unit) {
                val listener = FirebaseAuth.AuthStateListener { auth ->
                    currentUser = auth.currentUser
                }
                Firebase.auth.addAuthStateListener(listener)
                onDispose {
                    Firebase.auth.removeAuthStateListener(listener)
                }
            }

            val credentialManager = remember(this) { CredentialManager.create(this) }
            val scope = rememberCoroutineScope()

            JohnGptTheme(themePreference = themePreference) {
                val user = currentUser
                if (user == null) {
                    AuthScreen(
                        onAuthSuccess = {
                            currentUser = Firebase.auth.currentUser
                        }
                    )
                } else {
                    key(user.uid) {
                        val studyViewModel: StudyViewModel = viewModel(
                            key = user.uid,
                            factory = viewModelFactory {
                                initializer {
                                    val firestore = FirebaseFirestore.getInstance(
                                        appContext.getString(R.string.firestore_database_id)
                                    )
                                    val repository = StudyRepository(firestore, Firebase.auth)
                                    val pdfDao = PdfIndexDatabase.getInstance(appContext).pdfIndexDao()
                                    val pdfEngine = PdfEngine(appContext, pdfDao)
                                    val driveImporter = GoogleDriveImporter()
                                    val geminiEngine = GeminiStudyEngine()
                                    val pdfExporter = StudyNotesPdfExporter(appContext)

                                    StudyViewModel(
                                        appContext = appContext,
                                        currentUserId = user.uid,
                                        repository = repository,
                                        pdfDao = pdfDao,
                                        pdfEngine = pdfEngine,
                                        driveImporter = driveImporter,
                                        geminiEngine = geminiEngine,
                                        pdfExporter = pdfExporter,
                                        settingsRepository = settingsRepository
                                    )
                                }
                            }
                        )

                        JohnGptApp(
                            currentUser = user,
                            viewModel = studyViewModel,
                            onSignOut = {
                                signOut(
                                    credentialManager = credentialManager,
                                    scope = scope,
                                    onSignOutComplete = {
                                        currentUser = null
                                    }
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}
