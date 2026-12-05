package no.ringlog.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import dagger.hilt.android.AndroidEntryPoint
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import no.ringlog.app.data.local.TokenStore
import no.ringlog.app.data.repository.AuthRepository
import no.ringlog.app.data.repository.SalesRepository
import no.ringlog.app.ui.sales.SalesOrderFormScreen
import no.ringlog.app.ui.sales.SalesScreen
import no.ringlog.app.ui.auth.LoginScreen
import no.ringlog.app.ui.auth.RegisterScreen
import no.ringlog.app.ui.birds.BirdDetailScreen
import no.ringlog.app.ui.flocks.AddBirdScreen
import no.ringlog.app.ui.flocks.BatchAddBirdsScreen
import no.ringlog.app.ui.flocks.CreateFlockScreen
import no.ringlog.app.ui.flocks.FlockDetailScreen
import no.ringlog.app.ui.flocks.FlockListScreen
import no.ringlog.app.ui.flocks.FlockReportScreen
import no.ringlog.app.ui.hatches.HatchDetailScreen
import no.ringlog.app.ui.hatches.HatchFinishScreen
import no.ringlog.app.ui.hatches.HatchFormScreen
import no.ringlog.app.ui.hatches.HatchListScreen
import no.ringlog.app.ui.share.ShareScreen
import no.ringlog.app.ui.share.ShareTarget
import no.ringlog.app.ui.hatches.HatchViewModel
import no.ringlog.app.ui.log.DailyLogScreen
import no.ringlog.app.ui.theme.RingLogTheme
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var auth: AuthRepository
    @Inject lateinit var tokenStore: TokenStore
    @Inject lateinit var sales: SalesRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RingLogTheme {
                RingLogNavHost(auth, tokenStore, sales)
            }
        }
    }
}

private data class NavItem(val route: String, @StringRes val label: Int, val icon: ImageVector)

private val bottomNavItems = listOf(
    NavItem("flocks",  R.string.nav_flocks,  Icons.Default.Home),
    NavItem("log",     R.string.nav_log,     Icons.Default.DateRange),
    NavItem("hatches", R.string.nav_hatches, Icons.Default.Star),
    NavItem("sales",   R.string.nav_sales,   Icons.Default.ShoppingCart),
    NavItem("account", R.string.nav_account, Icons.Default.Person),
)

@Composable
private fun RingLogNavHost(auth: AuthRepository, tokenStore: TokenStore, sales: SalesRepository) {
    val navController = rememberNavController()
    val loggedIn by auth.loggedIn.collectAsStateWithLifecycle()

    if (!loggedIn) {
        val authNav = rememberNavController()
        NavHost(authNav, startDestination = "login") {
            composable("login") {
                LoginScreen(
                    onLoggedIn = {},
                    onRegister = { authNav.navigate("register") },
                )
            }
            composable("register") {
                RegisterScreen(
                    onRegistered = {},
                    onBack = { authNav.popBackStack() },
                )
            }
        }
        return
    }

    val salesEnabled by sales.enabled.collectAsStateWithLifecycle()
    val ownSalesEnabled by sales.ownEnabled.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { sales.load() }
    val navItems = bottomNavItems.filter { it.route != "sales" || salesEnabled }

    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val topLevel = bottomNavItems.map { it.route }
    val showBottomBar = topLevel.any { currentRoute == it }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    navItems.forEach { item ->
                        NavigationBarItem(
                            selected = currentRoute == item.route,
                            onClick = {
                                navController.navigate(item.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(item.icon, stringResource(item.label)) },
                            label = { Text(stringResource(item.label)) },
                        )
                    }
                }
            }
        }
    ) { padding ->
        NavHost(
            navController,
            startDestination = "flocks",
            modifier = Modifier.padding(padding),
        ) {
            composable("flocks") {
                FlockListScreen(
                    onFlockClick = { navController.navigate("flock/$it") },
                    onNewFlock   = { navController.navigate("flock/new") },
                )
            }
            composable("flock/new") {
                CreateFlockScreen(
                    onCreated = { flockId ->
                        navController.navigate("flock/$flockId") {
                            popUpTo("flock/new") { inclusive = true }
                        }
                    },
                    onBack = { navController.popBackStack() },
                )
            }
            composable("flock/{id}", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                val id = it.arguments!!.getInt("id")
                FlockDetailScreen(
                    flockId = id,
                    onBack = { navController.popBackStack() },
                    onBirdClick = { birdId -> navController.navigate("bird/$birdId") },
                    onReportClick = { fId, name ->
                        navController.navigate("report/$fId/${java.net.URLEncoder.encode(name, "UTF-8")}")
                    },
                    onAddBird  = { fId -> navController.navigate("flock/$fId/add-bird") },
                    onBatchAdd = { fId -> navController.navigate("flock/$fId/batch-add") },
                    onShare    = { fId -> navController.navigate("flock/$fId/share") },
                )
            }
            composable("flock/{id}/share", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                ShareScreen(
                    target = ShareTarget.FLOCK,
                    id     = it.arguments!!.getInt("id"),
                    onBack = { navController.popBackStack() },
                )
            }
            composable("flock/{id}/add-bird", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                val id = it.arguments!!.getInt("id")
                AddBirdScreen(
                    flockId = id,
                    onSaved = { navController.navigate("flock/$id") { popUpTo("flock/$id/add-bird") { inclusive = true } } },
                    onBack  = { navController.popBackStack() },
                )
            }
            composable("flock/{id}/batch-add", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                val id = it.arguments!!.getInt("id")
                BatchAddBirdsScreen(
                    flockId = id,
                    onBack  = { navController.popBackStack() },
                )
            }
            composable(
                "report/{flockId}/{flockName}",
                arguments = listOf(
                    navArgument("flockId")   { type = NavType.IntType },
                    navArgument("flockName") { type = NavType.StringType },
                )
            ) {
                FlockReportScreen(
                    flockId   = it.arguments!!.getInt("flockId"),
                    flockName = it.arguments!!.getString("flockName") ?: "",
                    onBack    = { navController.popBackStack() },
                )
            }
            composable("bird/{id}", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                val id = it.arguments!!.getInt("id")
                BirdDetailScreen(
                    birdId    = id,
                    onBack    = { navController.popBackStack() },
                    onDeleted = { navController.popBackStack() },
                    tokenStore = tokenStore,
                )
            }
            composable("log")     { DailyLogScreen() }
            composable("hatches") {
                HatchListScreen(
                    onHatchClick = { navController.navigate("hatch/$it") },
                    onNewHatch   = { navController.navigate("hatch/new") },
                )
            }
            composable("hatch/new") {
                HatchFormScreen(
                    hatchId  = null,
                    initial  = null,
                    onSaved  = { id ->
                        navController.navigate("hatch/$id") {
                            popUpTo("hatch/new") { inclusive = true }
                        }
                    },
                    onBack   = { navController.popBackStack() },
                )
            }
            composable("hatch/{id}", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                val id = it.arguments!!.getInt("id")
                HatchDetailScreen(
                    hatchId  = id,
                    onBack   = { navController.popBackStack() },
                    onEdit   = { navController.navigate("hatch/$id/edit") },
                    onFinish = { navController.navigate("hatch/$id/finish") },
                    onShare  = { navController.navigate("hatch/$id/share") },
                )
            }
            composable("hatch/{id}/finish", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                val id = it.arguments!!.getInt("id")
                val vm: HatchViewModel = androidx.hilt.navigation.compose.hiltViewModel(
                    remember(id) { navController.getBackStackEntry("hatch/$id") }
                )
                val hatch = (vm.detailState.collectAsStateWithLifecycle().value
                    as? HatchViewModel.DetailState.Success)?.hatch
                HatchFinishScreen(
                    hatchId             = id,
                    currentEggsHatched  = hatch?.eggs_hatched,
                    currentEggsBrooder  = hatch?.eggs_brooder,
                    currentEggsDiscarded = hatch?.eggs_discarded,
                    onFinished = { flockId ->
                        if (flockId != null) {
                            navController.navigate("flock/$flockId") {
                                popUpTo("hatches") { inclusive = false }
                            }
                        } else {
                            navController.popBackStack()
                        }
                    },
                    onBack = { navController.popBackStack() },
                )
            }
            composable("hatch/{id}/edit", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                val id = it.arguments!!.getInt("id")
                // We need the existing hatch data to pre-populate the form. Load it via the ViewModel.
                val vm: no.ringlog.app.ui.hatches.HatchViewModel = androidx.hilt.navigation.compose.hiltViewModel(
                    remember(id) { navController.getBackStackEntry("hatch/$id") }
                )
                val detailState by vm.detailState.collectAsStateWithLifecycle()
                val hatch = (detailState as? no.ringlog.app.ui.hatches.HatchViewModel.DetailState.Success)?.hatch
                HatchFormScreen(
                    hatchId = id,
                    initial = hatch,
                    onSaved = {
                        navController.navigate("hatch/$id") {
                            popUpTo("hatches") { inclusive = false }
                        }
                    },
                    onBack  = { navController.popBackStack() },
                )
            }
            composable("hatch/{id}/share", arguments = listOf(navArgument("id") { type = NavType.IntType })) {
                val id = it.arguments!!.getInt("id")
                ShareScreen(
                    target  = ShareTarget.HATCH,
                    id      = id,
                    onBack  = { navController.popBackStack() },
                )
            }
            composable("sales") {
                SalesScreen(
                    onNewOrder = { navController.navigate("sales/new-order") },
                    onShareShop = { navController.navigate("sales/share") },
                    onEditOrder = { id -> navController.navigate("sales/order/$id") },
                )
            }
            composable("sales/share") {
                no.ringlog.app.ui.sales.ShopShareScreen(onBack = { navController.popBackStack() })
            }
            composable("sales/new-order") {
                SalesOrderFormScreen(onBack = { navController.popBackStack() })
            }
            composable("sales/order/{id}") { entry ->
                SalesOrderFormScreen(
                    orderId = entry.arguments?.getString("id")?.toIntOrNull(),
                    onBack = { navController.popBackStack() },
                )
            }
            composable("account") {
                val scope = rememberCoroutineScope()
                AccountScreen(
                    username = tokenStore.username ?: "",
                    salesEnabled = ownSalesEnabled,
                    onSalesEnabled = { on -> scope.launch { sales.setOwnEnabled(on) } },
                    onLogout = { scope.launch { auth.logout() } },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountScreen(
    username: String,
    salesEnabled: Boolean,
    onSalesEnabled: (Boolean) -> Unit,
    onLogout: () -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.log_out_confirm_title)) },
            text  = { Text(stringResource(R.string.log_out_confirm_text)) },
            confirmButton = { TextButton(onClick = { showDialog = false; onLogout() }) { Text(stringResource(R.string.log_out)) } },
            dismissButton = { TextButton(onClick = { showDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.account)) }) }) { padding ->
        Column(Modifier.padding(padding).padding(16.dp)) {
            Text(stringResource(R.string.logged_in_as, username), style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.egg_sales), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.sales_enable_desc), style = MaterialTheme.typography.bodySmall,
                         color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
                Switch(checked = salesEnabled, onCheckedChange = onSalesEnabled)
            }
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = { showDialog = true },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.log_out)) }
        }
    }
}
