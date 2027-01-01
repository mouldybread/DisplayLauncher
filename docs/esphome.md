# Add Display Launcher to Home Assistant as an ESPHome device

Display Launcher can appear in Home Assistant as an ESPHome device. Home Assistant then shows a
select that launches an app, a sensor for the Remote install setting, and a service you can call from
automations. It uses ESPHome's native API on port **6054** (or the next free port, if another program holds it), with encryption. The REST API on port
9091 stays as it is and keeps working next to it. This feature is **off by default**.

The device is not an ESP board and does not pretend to be one. It offers only what is listed below.

## What you get in Home Assistant

| What | Kind | What it does |
|---|---|---|
| Launch app | Select | Choosing an app launches it, like `POST /api/launch`. The list is the apps the launcher can start. If two apps have the same name, the option is `Name (package.name)`. Its state is always unknown, because the device cannot tell which app is in front. |
| Remote install | Binary sensor (diagnostic) | Shows the **Remote install** setting of the device. Read only: Home Assistant cannot change it. |
| `launch_app` | Service | Takes a `package_name` and launches that app, like `POST /api/launch`. It is for automations that know the package name, and it works when two apps share a name. |

Home Assistant names the service `esphome.<device name>_launch_app`, with the dashes of the device name
turned into underscores. Check **Developer tools > Actions** for the exact name.

Not offered, on purpose: launching with an intent, uninstalling and uploading an APK (use the REST API
for those), the access code, and any way to change Remote install.

When an app is installed, removed or renamed, the device asks Home Assistant to reconnect so that the
select shows the new list. This takes up to about 5 seconds to notice and happens at most once every
30 seconds, so installing many apps in a row causes one reconnect.

## Turn it on and get the key

1. Open the control panel at `http://<device-ip>:9091` and log in with the access code.
2. Press **ESPHome** in the page header. A box opens.
3. Press **Turn on**. The box shows **On, running**, the device name, the port and the number of
   connected clients. If it says **On, not running**, the port could not be opened and the app keeps
   trying. Check that nothing else on the device uses ports 6054 to 6073.
4. Press **Show** to see the encryption key, or **Copy** to copy it without showing it. A shown key
   disappears after 60 seconds, when you press **Hide**, and when you leave the tab.

You can also switch ESPHome on or off with the **ESPHome: On/Off** button in the settings overlay on the
device (press D-pad down three times on the home screen). That works without the web interface, but the
key can only be read in the control panel.

The app uses port 6054. If another program on the device already holds it, the app tries 6055, 6056
and so on, up to 6073, and uses the first free port. The box shows the port in use. The mDNS record
carries that port, so Home Assistant finds it by itself; if you add the device by hand, enter the port
the box shows. After a restart the app starts from 6054 again, so it goes back to 6054 as soon as that
port is free.

Each of these ESPHome apps has its own default port, so several of them on one device do not take each other's port when they start in a different order: Glasshouse 6053, DisplayLauncher 6054, Stream Viewer 6055, ADB Auto Enable 6056. Before this change the app also started at 6053. The fallback to the next free port is kept for anything else that holds the port.
The key is 32 random bytes as base64 text (44 characters). It is made the first time it is needed and
kept on the device.

## Add the device in Home Assistant

Home Assistant may list the device as discovered, because the app publishes an mDNS record while
ESPHome is on. Open **Settings > Devices & services**, find the device, press **Add** and enter the key
when asked.

If the device is not discovered, add it by hand: **Settings > Devices & services > Add integration >
ESPHome**, enter the device's IP address and the port the control panel shows (6054 unless it was in use), and enter the key.

The name Home Assistant shows may not be the name in the control panel. Android gives the app its own
host name for discovery and the app cannot change that. The entities and the connection do not depend
on it.

## Replace the key

Press **Regenerate key** in the box, and press it again within 3 seconds to confirm. The new key is
saved first, and then every connected client is disconnected. The box shows the new key and how many
clients were disconnected. Home Assistant cannot connect again until it has the new key. It should ask for it, or you can remove the device and add it again. The old
key stops working for every client at once.

## Turn it off

Press **Turn off** in the box, or switch the **ESPHome: On** button in the settings overlay on the device to Off. The app closes its port and stops publishing its mDNS record, and Home
Assistant shows the device as unavailable. The key stays on the device.

## Security

- The key is the only protection of the ESPHome port (6054, or the next free one). Anyone on your network who has it can launch apps. Keep
  it out of screenshots, chats and logs.
- The control panel is served over plain HTTP, so the key crosses the network unencrypted when you show
  or copy it, like the access code does. Do it from a network you trust, and do not expose port 9091 or
  port 6054 to the internet.
- Release builds accept encrypted connections only. A client that does not use the key is closed. Debug
  builds also accept plaintext, for testing.
- The key is never written to a log, and the status route never returns it. Only the key and regenerate
  routes return it, and both need the access code.
- The key is stored with the access code in a private file that is excluded from backup and device
  transfer.

## Troubleshooting

- **Home Assistant says the key is wrong**: copy the key again from the control panel. After
  **Regenerate key** every client needs the new key.
- **The device is not discovered**: add it by IP address. Discovery uses mDNS, which some networks block
  between segments or on Wi-Fi.
- **The control panel says On, not running**: every port from 6054 to 6073 is in use, or the device has no
  network yet. The app retries by itself.
- **The select is missing**: the device has no launchable app, or the list was changed and Home Assistant
  has not reconnected yet.
- **The list of apps is cut**: a very long list does not fit in one message, so it is cut. The device
  log says `The app list was cut to fit one frame`.
- **The control panel is not reachable**: the key can only be read through it. Turn the **Web server**
  on again in the settings overlay on the device.

See [API.md](../API.md) for the four `/api/esphome/*` routes and
[design/esphome.md](./design/esphome.md) and [design/esphome-ui.md](./design/esphome-ui.md) for how it
works.
