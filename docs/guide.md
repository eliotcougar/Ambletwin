# Ambletwin user guide

Ambletwin is an ad-free Android app for setting a mock location. It runs on Android 8.0 or later.

## Use on a phone

1. Install the APK. In Android Settings, enable Developer options by tapping **Build number** seven times under **About phone** if necessary.
2. Open **Developer options → Select mock location app** and choose **Ambletwin**. Leave the phone’s main Location setting on.
3. Tap a point on the map or search for an address. The search field also accepts decimal coordinates, such as `41.87874, -87.63596`.
4. Choose **Manual** for the selected pin or **Schedule** for the current routine, then turn on the switch. You can change modes during playback. Turn off the switch or tap **Stop** in the ongoing notification to end the session.

## Location library

Tap **Save** on a pin to add it to the **Location library**. The list icon on the map opens the library. A **Point** stays fixed. A **Radius** uses the pin as its center and shows the area on the map. Ambletwin starts from a random point and picks a new waypoint every time the interval in **Settings** expires. The default is five minutes. The orange line shows the current segment, capped at 1.4 m/s times the interval. The orange dot moves along it at walking speed and waits if it reaches the waypoint early. Use the library to select, edit, or delete a saved location.

In the **Location library**, choose **Add → New route**. Set **Start** and **End** using the map or address search, then tap **Generate route** to preview a driving path. Save the route to reuse it offline. During playback, Ambletwin moves along the path over the estimated driving time and holds the endpoint when it arrives. Generating a route sends the two endpoints to [FOSSGIS’s OSRM service](https://routing.openstreetmap.de/about.html).

Saved locations appear on the map as small icons for Points, Radii, and Routes. Route icons mark the start. The location shown in the bottom card uses the larger pin. Tap a saved icon to use it, edit it, or schedule a visit. When icons overlap, choose from the matching locations. Selecting a pin while the schedule is paused switches to Manual. During playback, Ambletwin asks before switching away from the schedule.

The **Location library** opens as a full-screen, alphabetical list. Search by name, filter by location type, or drag the scroll thumb to browse. For a Point or Radius, choose **Edit → Move on map**, then tap the map or use address or coordinate search. Tap **Save position** to update the saved location and the time zone used by its scheduled intervals. Before deletion, Ambletwin lists the affected stops, drives, Groups and Home setting. Choose **Replace** to assign a compatible location or remove the affected entries together with the location. Use **Edit** on a Route to move an endpoint and regenerate the road path.

Choose **Add → New point** or **Add → New radius** to save a location from the library. Tap the map or search for the position, choose **Continue**, then enter a name and, for a Radius, the distance in meters. Saving returns to the library while any active mock session continues.

## Groups and preferences

Choose **Add → New group** to combine saved Points, Radii, and Routes. By default each scheduled visit uses one randomly chosen member. An incoming scheduled drive locks that pick when it departs, and the destination interval uses the same member. The schedule uses the first member’s time zone at the time you assign the Group to an interval. Selecting a Group directly from the library picks one member for manual playback.

Use **Edit group → Selection preferences** to set relative weights from 1× to 10× and avoid up to five recent members. At 4×, a member is four times as likely as a 1× member when both are eligible. If only recent members fit, Ambletwin relaxes the repeat limit so the visit can still happen. Manual picks, fixed hours and flexible visits track their own recent choices. Existing Groups start with equal weights and repeats allowed.

## Fixed stops and drives

Tap the calendar icon on the map to open **Schedule**. Choose **Add → Add fixed hours** to assign a saved location, start and end times, and repeat days. **Edit stops** lists rules by local start time. Use **Show** to filter by the days on which intervals start, and drag the scroll thumb to jump through a long list. **Settings → Choose workdays** defaults to Monday through Friday. The remaining days are weekends, and both presets follow changes to your workweek.

Days and times use the location’s time zone, the center’s time zone for a Radius, or the start point’s time zone for a Route. Intervals are set to every day by default. An end time earlier than the start time runs into the next day from the selected start day. If intervals overlap, the one that started most recently takes precedence.

In **Schedule options** (⋮), choose **Generate drive between points** to connect two consecutive, non-overlapping Point stops. Ambletwin saves the road route and moves the first stop’s effective end earlier by the estimated drive time, rounded up to whole minutes. The drive ends at the first stop’s original end time and the next stop keeps its start time. The drive runs on days when the two stops are consecutive. In **Edit stops**, tap the drive’s row to remove it and restore the stop’s full interval.

**Generate drive** also connects consecutive stops involving Groups. Ambletwin generates and saves the possible road paths at setup and uses the selected pair’s travel time at playback. The schedule list shows the earliest possible departure for these drives. After a stop moves, the destination changes, or a Group gains members, Ambletwin checks configured drives automatically and requests missing road paths. It reuses matching routes and ignores paths with obsolete endpoints. New paths require a connection and send their endpoints to the routing service. Use **Retry roads** after a failed download. If the drive no longer fits, extend the first stop. A Route member connects at its start on arrival and at its end on departure. A Radius connects at its center.

Ambletwin switches locations automatically as intervals begin. Between intervals, including days with no scheduled starts, it uses the location from the closest earlier interval by its end time.

## Preview and change a day

**Schedule → Day plan** shows drives, visits, fixed hours, and waiting between stops in each location’s local time. Drive times use the departure location’s time zone. Browse to another local date or tap a stop for actions. **Week** shows seven consecutive days. Tap a weekday to jump to it or tap its full date heading to open Day plan. Dates with a conflict have an exclamation mark.

Choose **Menu → Show week routes** on the map to preview the remaining drives today and the next six local dates. Purple lines follow the scheduled roads, including Group visits, connecting drives, and returns. The selected route stays green. Tap **Next 7 days** to pick one date, **Fit** to bring all displayed drives into view, or **×** to hide the preview. Ambletwin remembers whether the preview is on. You can use it in Manual mode or with playback off.

Tap an upcoming fixed stop or flexible visit and choose **Edit this date only**, **Skip this date** or **Edit recurring stop**. A dated change uses the local date on which the visit starts, even if it ends after midnight. Tap a changed or skipped row and choose **Restore recurring stop** to undo the change. An explicit one-time visit edit includes it in the day’s draw regardless of the recurring probability. It still needs to fit.

On **Day plan**, open **⋯ → Regenerate day** to draw new times, stays, probability outcomes and Group choices. This keeps completed visits, trips underway, and explicit one-time changes. Fixed times do not move. A tightly constrained day may look the same after regeneration.

Tap **Start schedule** to begin playback from the Schedule screen. Use **Schedule options** (⋮) to choose Home, generate drives, retry road downloads or switch back to a manual location.

While editing a visit or fixed stop, **Adjacent stops** shows the calculated previous and next stops in local time, including arrival and stay ranges for flexible visits. The preview updates as you edit and uses the date of the occurrence you opened from the day plan. It includes calculated drives to and from the stop. Edits survive screen rotation. Search by name when choosing a stop, Home or Group members.

## Flexible visits

Each flexible visit has a **Probability** from 0% to 100% and a **Priority** of Low, Normal or High. The defaults are 100% and Normal. A 70% visit gets one draw per eligible local date, kept across restarts. To include a visit that was left out by chance, tap **Not selected → Include this visit**. Fixed hours take precedence. Within the remaining time the planner fits as many High visits as it can, then Normal, then Low.

Tap **Add → Add visit** and choose a saved location or Group. Pick an exact arrival time or a window, then a fixed stay duration or a range. After the visit, choose **Continue schedule**, return Home, or go straight to another saved Point or Radius. **Continue schedule** allows waiting at the visit location until the next drive. The other choices depart as soon as the stay ends. A Radius used as Home connects at its center and Ambletwin walks within the area while at home. Arrival windows and repeat days use the destination’s local time. A latest time before the earliest time extends the window into the next day.

For a flexible visit to a Group of two or more places, scroll to **More Group stops**. Move the **Continue** slider above zero and choose the total stop limit, including the first. With a 50% chance and a limit of three, half the trips try a second place and a quarter try a third. The visit’s separate probability controls whether the outing happens at all. Extra stops are off by default.

The arrival window applies to the first place. Each stop gets its own stay drawn from the same range. Ambletwin chooses distinct members using the Group’s weights and recent choices, generates road routes between stops, and leaves for Home or your chosen final location after the last stay. The editor previews the sequence and driving times. Day plan and Week number the stops. Changes to a single date apply to the whole outing. If a road is unavailable or another appointment would be missed, the trip can be shorter. Once the first drive begins, regeneration keeps the trip together.

Ambletwin prepares road paths automatically, fits visits between fixed appointments, and saves the queued itinerary for offline playback. Ambletwin compares arrival windows across time zones and fits as many compatible visits as it can around fixed hours. The day plan explains why a visit could not be placed. When a drive would arrive too late, open the visit and tap **Extend arrival window** to preview the suggested adjustment before saving. Incomplete itineraries are recalculated when road data becomes available. Ambletwin keeps publishing the last valid location. Home is the starting point when there’s no previous stop.

## Playback and data sources

The selected pin shows its local time even when mock location is off. The clock uses the phone’s time format and Android’s time-zone rules. It works offline using the [BikepackPro time-zone raster](https://github.com/trinmaja/bikepackpro-tzraster/tree/6e0784c6782a72267a8708d9a08f8b43ebfaa81b), derived from Timezone Boundary Builder 2026c and OpenStreetMap and distributed under ODbL 1.0.

An active session publishes fixes from a foreground service. While Ambletwin is visible, it sends a fix every second. In the background it sends moving fixes every two seconds and stationary fixes every five seconds while Android is awake. The phone can sleep between uses. Ambletwin refreshes the fix on screen wake and requests a wake-up at the next schedule boundary. Android's deepest idle modes can defer that alarm. After an in-place app update, Ambletwin resumes the saved pin or armed schedule if Ambletwin is still selected as the mock location app and Android Location is on. Start a new session after a force-stop or reboot. Android marks these fixes as mock.

On devices with Google Play services, grant approximate location when Ambletwin asks to enable Fused Location Provider support for apps such as Google Maps. Ambletwin uses that provider’s mock mode during the session and releases it when the switch is turned off.

Mock fixes report ground elevation estimated from [Mapzen Terrain Tiles](https://registry.opendata.aws/terrain-tiles/). Ambletwin downloads tiles for the mocked area in the background and reuses cached tiles offline. Fixes continue while elevation is unavailable. The app reports WGS84 ellipsoid altitude and also reports mean sea level altitude on Android 14 and later. Reported GPS accuracy varies between fixes. Point coordinates stay fixed and report a small speed of 0.04–0.35 m/s.

The map uses OpenFreeMap and OpenStreetMap data. Address search sends submitted queries to Photon. Map tiles and address search require a connection. Mock location and coordinate entry work without one.

## Export and import

In **Menu → Configuration**, choose **Export configuration** and select a private folder in the Android file picker. The dated JSON file is unencrypted and contains precise coordinates and times. Export works during playback. Ambletwin uses the Android document picker and needs no general storage permission.

The backup includes the library and Group preferences, saved routes, Home, fixed stops, flexible visits, connecting drives, one-time changes, the manual pin, workdays, radius interval, schedule mode and week preview setting. It includes cached roads and time zones for current locations. The file keeps its format identifier across app name changes.

Choose **Import configuration** to validate a file and review its date, counts and Home. Turn playback off before choosing **Replace**. This replaces your current configuration, so export a copy first if you might want to undo it. Canceling or picking an invalid file leaves your current setup intact.

Playback stays off after import. The phone keeps its own Android permissions and mock provider settings. Ambletwin rebuilds the itinerary from the imported rules and random seeds. A trip in progress, recent picks and the exact playback position are not restored. Missing roads may be requested from the routing service. The file size limit is 16 MiB.

## Reproducing the elevation grid

The bundled EGM96 asset uses the [public-domain NGA 15-minute grid](https://github.com/OSGeo/PROJ-data/blob/master/us_nga/us_nga_README.txt). To reproduce it, download the [PROJ GTX grid](https://download.osgeo.org/proj/vdatum/egm96_15/egm96_15.gtx), skip the 40-byte header and convert each big-endian 32-bit float in meters to a big-endian signed 16-bit integer rounded to centimeters. Keep all 721 rows and 1,440 columns in their original order, south to north and eastward from −180° longitude.
