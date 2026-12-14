package dev.tvsopen.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.R
import dev.tvsopen.session.Ride
import dev.tvsopen.session.Session
import dev.tvsopen.ui.SectionLabel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ride totals and the five most recent rides. */
internal fun LazyListScope.ridesSection() {
    item { SectionLabel(stringResource(R.string.more_section_rides)) }
    item {
        // Collected here, not in MainActivity: ride distance changes with
        // telemetry, and hoisting it recomposed the entire More screen.
        val rides by Session.rides.collectAsStateWithLifecycle()
        val totalRides by Session.totalRides.collectAsStateWithLifecycle()
        val totalDistanceKm by Session.totalRideDistanceKm.collectAsStateWithLifecycle()
        RidesCard(rides = rides, totalRides = totalRides, totalDistanceKm = totalDistanceKm)
    }
}

@Composable
internal fun RidesCard(
    rides: List<Ride>,
    totalRides: Int,
    totalDistanceKm: Double,
    modifier: Modifier = Modifier,
) {
    // SimpleDateFormat is not cheap and is not thread-safe to share; one
    // remembered instance per card, not one per row on every recomposition.
    val formatter = remember { SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()) }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(
                    R.string.more_rides_summary,
                    totalRides,
                    String.format(Locale.US, "%.1f", totalDistanceKm),
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                stringResource(R.string.more_rides_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (rides.isEmpty()) {
                Text(
                    stringResource(R.string.more_rides_empty),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                rides.take(5).forEach { ride ->
                    val whenText = formatter.format(Date(ride.startedAt))
                    val dist = stringResource(
                        R.string.more_ride_distance,
                        String.format(Locale.US, "%.1f", ride.distanceKm),
                    )
                    val dur = if (ride.inProgress) {
                        stringResource(R.string.more_ride_in_progress, ride.durationMinutes())
                    } else {
                        stringResource(R.string.more_ride_minutes, ride.durationMinutes())
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                whenText,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                dur,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(dist, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
