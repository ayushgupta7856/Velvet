package com.velvet.app.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.data.model.UserProfile
import com.velvet.app.core.data.repo.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class UserProfileViewModel @Inject constructor(private val repo: SettingsRepository) : ViewModel() {
    var profile by mutableStateOf<UserProfile?>(null)
        private set
    init { viewModelScope.launch { profile = repo.currentProfile() } }
    fun save(p: UserProfile, done: () -> Unit) = viewModelScope.launch { repo.saveProfile(p); done() }
}

/** Layer-1 memory: the profile all characters share. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserProfileScreen(onBack: () -> Unit, vm: UserProfileViewModel = hiltViewModel()) {
    val p = vm.profile
    Scaffold(topBar = {
        TopAppBar(title = { Text("Your profile") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } })
    }) { pad ->
        if (p == null) return@Scaffold
        var name by remember { mutableStateOf(p.name) }
        var age by remember { mutableStateOf(p.age?.toString() ?: "") }
        var city by remember { mutableStateOf(p.city) }
        var job by remember { mutableStateOf(p.job) }
        var interests by remember { mutableStateOf(p.interests.joinToString(", ")) }
        var people by remember { mutableStateOf(p.importantPeople) }
        var prefs by remember { mutableStateOf(p.preferences) }
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Every character knows this about you.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth(), label = { Text("Name or nickname") })
            OutlinedTextField(age, { age = it.filter(Char::isDigit).take(3) }, Modifier.fillMaxWidth(), label = { Text("Age") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(city, { city = it }, Modifier.fillMaxWidth(), label = { Text("City") })
            OutlinedTextField(job, { job = it }, Modifier.fillMaxWidth(), label = { Text("Job") })
            OutlinedTextField(interests, { interests = it }, Modifier.fillMaxWidth(), label = { Text("Interests (comma separated)") })
            OutlinedTextField(people, { people = it }, Modifier.fillMaxWidth(), label = { Text("Important people in your life") })
            OutlinedTextField(prefs, { prefs = it }, Modifier.fillMaxWidth(), label = { Text("Preferences (food, music, how you like to be talked to…)") })
            Button(onClick = {
                vm.save(p.copy(name = name.trim(), age = age.toIntOrNull()?.takeIf { it >= 18 }, city = city.trim(), job = job.trim(),
                    interests = interests.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                    importantPeople = people.trim(), preferences = prefs.trim()), onBack)
            }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
        }
    }
}
