<p align="center">
  <img src="docs/twin-trails.svg" width="104" height="104" alt="Twin Trails, two parallel paths in mint and white">
</p>

<h1 align="center">Ambletwin</h1>

<p align="center"><strong>A mock location app for Android that follows a daily routine.</strong></p>

<p align="center">
  <a href="#get-started">Get started</a> ·
  <a href="#moving-from-geolife">Move from Geolife</a> ·
  <a href="docs/guide.md">User guide</a> ·
  <a href="#build-from-source">Build from source</a>
</p>

Set a pin, walk around a neighborhood, or plan an entire week. Ambletwin connects stops by road, keeps appointments in each destination’s local time and lets you decide how much each day can vary.

<p align="center">
  <img src="docs/map.png" width="31%" alt="Ambletwin map showing a 160-meter Home radius and the next seven days of drives in Chicago">
  &nbsp;
  <img src="docs/day-plan.png" width="31%" alt="Day plan showing the morning commute, studio hours, lunch and the drive home">
  &nbsp;
  <img src="docs/library.png" width="31%" alt="Searchable location library with saved points, a radius, routes and a lunch Group">
</p>

## A different lunch spot each day

Suppose work ends at noon. You want to arrive at a café between **12:15 and 1:15**, stay **30–40 minutes**, then drive home.

1. Save your cafés in the **Location library** and put them in a Group called **Lunch spots**.
2. In **Schedule → Add visit**, choose the Group, set the arrival window and stay range, then choose **Return Home**.
3. Open **Day plan** to see which café fits and when to leave. Choose **Menu → Show week routes** on the map to see the drives for the next seven days.

Give a favorite café more weight, avoid recent picks, or allow a second stop. Once the drive starts, the destination stays fixed for that outing.

## What you can simulate

| Mode | Behavior |
| --- | --- |
| [Point](docs/guide.md#location-library) | Hold a single position. Search by address, enter coordinates or tap the map. |
| [Radius](docs/guide.md#location-library) | Walk between waypoints inside a circle. Distance is capped by the time available at walking speed. |
| [Route](docs/guide.md#location-library) | Generate a road route from two pins, follow it over its estimated driving time and hold the endpoint. |
| [Group](docs/guide.md#groups-and-preferences) | Pick from saved locations with weights, repeat limits and optional extra stops. |
| [Schedule](docs/guide.md#fixed-stops-and-drives) | Combine fixed hours, flexible visits, workdays, weekends and one-time changes. Gaps keep the last location active. |

## Get started

Ambletwin runs on **Android 8.0 or later**. It has no ads and requires no account.

1. [Build the APK](#build-from-source) and install it on your device.
2. Enable Developer options by tapping **Build number** seven times in Android’s **About phone** settings.
3. Open **Developer options → Select mock location app** and choose **Ambletwin**. Keep Android Location enabled.
4. Choose **Manual** for a pin or **Schedule** for a routine, then turn on the switch. Tap **Stop** in the ongoing notification to finish.

Android marks these locations as mock. Apps may choose how to handle them. Playback runs in a foreground service. Deep sleep can delay scheduled transitions.

## Moving from Geolife

Ambletwin has its own Android application ID, `io.github.eliotcougar.ambletwin`. You can keep both apps installed during the move.

1. In **Geolife 0.11.0**, open **Menu → Configuration → Export configuration**. Save the JSON file privately, then switch off Geolife.
2. In Ambletwin, open **Menu → Configuration → Import configuration**. Choose the file, check the counts and Home, then tap **Replace**. Export any existing Ambletwin setup first if you want to keep it.
3. Select **Ambletwin** as Android’s mock location app. Check your library and schedule before starting playback.

The backup preserves locations, Groups, roads, rules, dated edits and settings. Playback stays off after import. Android permissions and the position within an active trip stay with the original installation. See [export and import](docs/guide.md#export-and-import) for details.

## Privacy and offline use

The library and schedule are stored on the device. Backups are **unencrypted** and include precise locations and times. Coordinate entry, time-zone lookup and saved routes work offline.

| When you use | Data sent |
| --- | --- |
| Map | The visible region determines tile requests to [OpenFreeMap](https://openfreemap.org/). |
| Address search | Submitted search text goes to [Photon](https://photon.komoot.io/). |
| Road generation | Route endpoints go to [FOSSGIS’s OSRM service](https://routing.openstreetmap.de/about.html). Missing roads can be requested automatically after an import or schedule change. |
| Elevation | The terrain tile containing the simulated position is requested from [Mapzen Terrain Tiles](https://registry.opendata.aws/terrain-tiles/) and cached locally. |

## Build from source

Use JDK 17 or later and Android SDK Platform 37. Set `ANDROID_HOME` or open the project in Android Studio.

```sh
./gradlew :app:assembleDebug :app:lintDebug
```

On Windows, use `.\gradlew.bat` in PowerShell. The installable APK is written to `app/build/outputs/apk/debug/app-debug.apk`. A fresh checkout uses your local Android debug key. To update an existing installation in place, use the same signing key.

After the debug build, run `.\qa\routines\test.ps1` on Windows with Android Studio installed. The desktop suite tests planning, Group selection, route previews, damaged backups and [a Geolife 0.11.0 export](qa/routines/fixtures/geolife-0.11.0.json) with a fictional Chicago routine. The tests run without a phone or network.

## Data credits

Map data and road geometry in the example come from [OpenStreetMap contributors](https://www.openstreetmap.org/copyright). Maps use [MapLibre](https://maplibre.org/), OpenFreeMap and [OpenMapTiles](https://openmaptiles.org/). Routes use [OSRM](https://project-osrm.org/) via FOSSGIS.

The bundled [BikepackPro time-zone raster](https://github.com/trinmaja/bikepackpro-tzraster/tree/6e0784c6782a72267a8708d9a08f8b43ebfaa81b) derives from [Timezone Boundary Builder](https://github.com/evansiroky/timezone-boundary-builder) and OpenStreetMap under [ODbL 1.0](app/src/main/assets/timezone/ODbL.txt). The elevation grid uses [NGA EGM96 data](https://download.osgeo.org/proj/vdatum/egm96_15/). See [terrain data credits](https://github.com/tilezen/joerd/blob/master/docs/attribution.md) and **Menu → Data credits** for the full list of sources.
