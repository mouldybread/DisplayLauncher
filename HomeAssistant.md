# Home Assistant Integration Guide

Complete guide for integrating Display Launcher with Home Assistant for automated digital signage, kiosk management, and stream controller integration using REST commands and intent extras.

## Overview

Display Launcher's REST API allows Home Assistant to control target Android displays based on:

- **Time schedules** - Content rotation throughout the day.
- **Presence & Motion** - Waking displays or loading state-specific views when movement or user presence is detected.
- **Doorbell & Alarm Events** - Automating popups and deep links (e.g., camera feeds on doorbell ring).
- **Custom App Parameters** - Passing intent extras directly to target applications (such as camera names, media URLs, or display parameters).



## Prerequisites

1. Display Launcher installed and set as the default launcher on target Android devices.
2. Static IP addresses assigned to target Android devices. Address each device by IP: the server refuses requests that name it by hostname.
3. Home Assistant instance on the same local network.
4. An API token from each device (see [API tokens](#api-tokens)). Making one needs the device's access code, which is in the settings overlay on the device (press D-pad down three times on the home screen).
5. Reference documentation: [API Reference](./API.md), [README](./README.md).

> [!WARNING]
> Display Launcher uses plain HTTP, so the API token and the access code cross your network unencrypted. Keep Home Assistant and the displays on a trusted network.

## API tokens

Home Assistant signs in with an API token, sent as `Authorization: Bearer <token>`. On each device's control panel (`http://<device-ip>:9091`, logged in with the access code), go to **API Token** and press **Make token**. The token is shown once; copy it then.

Each device has its own token, so the REST commands below look the token up by IP address. Keep the tokens in `secrets.yaml`:

```yaml
# secrets.yaml: one entry per device IP
display_launcher_api_token: >-
  {{ {"192.168.1.100": "Bearer 0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
      "192.168.1.101": "Bearer 1123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
      "192.168.1.102": "Bearer 2123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"}[device_ip] }}
```

Why a token and not the access code: wrong access codes are rate limited, and twenty of them within ten minutes, from any device on the network, lock every access-code client out for a while. The token has 256 bits, so it is not rate limited and keeps working during a lockout. A wrong token gets `401`.

- **Replace** on the control panel makes a new token, and the old one stops working at once. Update the entry and reload REST commands.
- **Remove token** turns the token off.
- **New code** on the device also removes the token, so anyone who knew the old code loses access. Make a new token afterwards.

The `X-Access-Code` header still works everywhere the token does, so existing configurations keep working. To keep using it, write `X-Access-Code: !secret display_launcher_access_code` instead of the `Authorization` line, with the codes in `secrets.yaml` in the same per-IP form.

### Upgrading from 0.3.x

Earlier versions had no authentication. After upgrading Display Launcher:

1. Add the `headers:` block shown below to every `display_launcher_*` REST command, and the tokens to `secrets.yaml`.
2. Make sure every `device_ip` is an IP address, not a hostname.
3. Reload REST commands. A failed call now shows HTTP `401` (missing or wrong code), `403` (hostname or a turned-off feature) or `429` (locked out after wrong codes) in the Home Assistant log.
4. If you use `display_launcher_uninstall_app`, turn on **Remote install** in the device's settings overlay; it is off by default.
5. Expect an HTTP error status where a failed launch used to return `200` with `"success": false`. Launching an app that is not installed, or an intent no activity handles, is now `404`; a bad request is `400`; a device failure is `500`. A launch that Android probably blocked because the launcher was in the background is `409` (see [Background launches](./API.md#background-launches)).
6. A successful uninstall request returns `202`: the dialog is open on the device and someone has to confirm it there.
7. A `display_launcher_launch_intent` call that sets `data` and leaves `action` empty is now a `VIEW` intent. The default payload below sends `android.intent.action.MAIN`, so it still opens the app's main screen.



## REST Commands Setup

Add the following REST commands to your `configuration.yaml` (or within a package file). These commands provide endpoints for standard app launches, intent launches with extras, and remote package removal.

```yaml
rest_command:
  # Launch app on a specific device by package name
  display_launcher_launch_app:
    url: "http://{{ device_ip }}:9091/api/launch"
    method: POST
    content_type: "application/json"
    headers:
      Authorization: !secret display_launcher_api_token
    payload: '{"packageName":"{{ package_name }}"}'

  # Launch app with intent actions, data URIs, and extra string parameters
  display_launcher_launch_intent:
    url: "http://{{ device_ip }}:9091/api/launch-intent"
    method: POST
    content_type: "application/json"
    headers:
      Authorization: !secret display_launcher_api_token
    payload: >-
      {
        "packageName": "{{ package_name }}",
        "action": "{{ action | default('android.intent.action.MAIN') }}",
        "data": "{{ data | default('') }}",
        "extra_string": "{{ extra_string | default('') }}"
      }
    timeout: 10

  # Trigger remote uninstall prompt on target device.
  # Needs Remote install turned on in the device's settings overlay.
  display_launcher_uninstall_app:
    url: "http://{{ device_ip }}:9091/api/uninstall"
    method: POST
    content_type: "application/json"
    headers:
      Authorization: !secret display_launcher_api_token
    payload: '{"packageName":"{{ package_name }}"}'
```

After updating `configuration.yaml`, reload REST commands via **Developer Tools → YAML → REST Commands**.



## Input Helpers

Define input helpers in Home Assistant to facilitate dashboard controls and dynamic UI selection.

### Input Selects

```yaml
input_select:
  display_launcher_device:
    name: Target Display Device
    options:
      - All Devices
      - Living Room (192.168.1.100)
      - Kitchen (192.168.1.101)
      - Bedroom (192.168.1.102)
    initial: Living Room (192.168.1.100)
    icon: mdi:television

  display_launcher_app:
    name: Target Application
    options:
      - Chrome (com.android.chrome)
      - YouTube (com.google.android.youtube)
      - Netflix (com.netflix.mediaclient)
      - Stream Viewer (com.tpn.streamviewer)
    icon: mdi:application

  stream_viewer_camera:
    name: Stream Viewer Camera
    options:
      - FRONTDOOR
      - DRIVEWAY
      - BACKYARD
      - GARAGE
    initial: FRONTDOOR
    icon: mdi:cctv
```

### Input Text

```yaml
input_text:
  youtube_video_id:
    name: YouTube Video ID
    initial: ""
    icon: mdi:youtube
```



## Scripts

### Launch App Handler

Generic script parsing device IP and package name from input string helpers.

```yaml
script:
  launch_display_app:
    alias: Launch Display App
    fields:
      device:
        description: Device selection string containing IP address
        example: "Living Room (192.168.1.100)"
      app:
        description: Application selection string containing package name
        example: "Chrome (com.android.chrome)"
    sequence:
      - variables:
          device_ip: >
            {% if "(" in device and ")" in device %}
              {{ device.split("(")[1].split(")")[0] }}
            {% else %}
              {{ device }}
            {% endif %}
          package_name: >
            {% if "(" in app and ")" in app %}
              {{ app.split("(")[1].split(")")[0] }}
            {% else %}
              {{ app }}
            {% endif %}
      - choose:
          - conditions:
              - condition: template
                value_template: "{{ device == 'All Devices' }}"
            sequence:
              - action: rest_command.display_launcher_launch_app
                data:
                  device_ip: "192.168.1.100"
                  package_name: "{{ package_name }}"
              - action: rest_command.display_launcher_launch_app
                data:
                  device_ip: "192.168.1.101"
                  package_name: "{{ package_name }}"
              - action: rest_command.display_launcher_launch_app
                data:
                  device_ip: "192.168.1.102"
                  package_name: "{{ package_name }}"
        default:
          - action: rest_command.display_launcher_launch_app
            data:
              device_ip: "{{ device_ip }}"
              package_name: "{{ package_name }}"
```

### Launch YouTube Video

```yaml
script:
  launch_youtube_video:
    alias: Launch YouTube Video
    fields:
      device_ip:
        description: Target device IP address
        example: "192.168.1.100"
      video_id:
        description: YouTube video identifier
        example: "dQw4w9WgXcQ"
    sequence:
      - action: rest_command.display_launcher_launch_intent
        data:
          device_ip: "{{ device_ip }}"
          package_name: "com.google.android.youtube"
          action: "android.intent.action.VIEW"
          data: "vnd.youtube://{{ video_id }}"
```

### Launch Stream Viewer Camera

```yaml
script:
  launch_camera_view:
    alias: Launch Camera View
    fields:
      device_ip:
        description: Target device IP address
        example: "192.168.1.100"
      camera_name:
        description: Camera name identifier passed via intent extra
        example: "FRONTDOOR"
    sequence:
      - action: rest_command.display_launcher_launch_intent
        data:
          device_ip: "{{ device_ip }}"
          package_name: "com.tpn.streamviewer"
          action: "android.intent.action.MAIN"
          data: ""
          extra_string: "camera_name:{{ camera_name }}"
```

### Open Web URL in Browser

```yaml
script:
  display_open_url:
    alias: Display Open URL
    fields:
      device_ip:
        description: Target device IP address
        example: "192.168.1.100"
      url:
        description: Destination HTTP/HTTPS URL
        example: "https://example.com"
    sequence:
      - action: rest_command.display_launcher_launch_intent
        data:
          device_ip: "{{ device_ip }}"
          package_name: "com.android.chrome"
          action: "android.intent.action.VIEW"
          data: "{{ url }}"
```



## Automation Examples

### Schedule-Based Application Launching

```yaml
automation:
  - alias: "Display Schedule: Morning Dashboard"
    trigger:
      - trigger: time
        at: "07:00:00"
    action:
      - action: script.launch_display_app
        data:
          device: "192.168.1.100"
          app: "io.homeassistant.companion.android"

  - alias: "Display Schedule: Evening Entertainment"
    trigger:
      - trigger: time
        at: "19:00:00"
    action:
      - action: script.launch_display_app
        data:
          device: "192.168.1.100"
          app: "com.netflix.mediaclient"
```

### Motion Sensor Activation

```yaml
automation:
  - alias: "Display: Switch to Home Assistant on Motion"
    trigger:
      - trigger: state
        entity_id: binary_sensor.living_room_motion
        to: "on"
    condition:
      - condition: time
        after: "06:00:00"
        before: "23:00:00"
    action:
      - action: script.launch_display_app
        data:
          device: "192.168.1.100"
          app: "io.homeassistant.companion.android"
```

### Doorbell Event Integration

```yaml
automation:
  - alias: "Display: Show Front Door Camera on Doorbell Press"
    trigger:
      - trigger: state
        entity_id: binary_sensor.doorbell_ring
        to: "on"
    action:
      - action: script.launch_camera_view
        data:
          device_ip: "192.168.1.100"
          camera_name: "FRONTDOOR"
```



## Advanced Examples

### Synchronized Multi-Display Launch

```yaml
script:
  launch_all_displays_sync:
    alias: Synchronized Launch across All Displays
    fields:
      package_name:
        description: Target package identifier
        example: "com.android.chrome"
    sequence:
      - parallel:
          - action: rest_command.display_launcher_launch_app
            data:
              device_ip: "192.168.1.100"
              package_name: "{{ package_name }}"
          - action: rest_command.display_launcher_launch_app
            data:
              device_ip: "192.168.1.101"
              package_name: "{{ package_name }}"
          - action: rest_command.display_launcher_launch_app
            data:
              device_ip: "192.168.1.102"
              package_name: "{{ package_name }}"
```

### Dynamic Camera Rotation Sequence

```yaml
automation:
  - alias: "Display: Rotate Security Cameras"
    trigger:
      - trigger: time_pattern
        minutes: "/5"
    action:
      - action: rest_command.display_launcher_launch_intent
        data:
          device_ip: "192.168.1.100"
          package_name: "com.tpn.streamviewer"
          action: "android.intent.action.MAIN"
          extra_string: >
            {% set cameras = ['FRONTDOOR', 'DRIVEWAY', 'BACKYARD', 'GARAGE'] %}
            {% set index = (now().minute // 5) % 4 %}
            camera_name:{{ cameras[index] }}
```



## Intent Extras Integration

### Multi-Extra Key-Value Formatting

The `extra_string` field accepts comma-separated key-value pairs formatted as `key1:value1,key2:value2`.

Values that look like canonical numbers or booleans are sent to the app as numbers or booleans: `timeout:30` is the number 30, `muted:true` is a boolean. Text such as `007` or `1e3` stays text. To send a number-looking value as text, use an individual `extra_<key>` JSON string instead. The full rules are in the [API Reference](./API.md#intent-extras-reference).

```yaml
script:
  launch_app_multi_extras:
    alias: Launch App with Multiple Extras
    fields:
      device_ip:
        description: Device IP
      package_name:
        description: Target Package Name
      extra_pairs:
        description: Formatted extra string (e.g., key1:val1,key2:val2)
    sequence:
      - action: rest_command.display_launcher_launch_intent
        data:
          device_ip: "{{ device_ip }}"
          package_name: "{{ package_name }}"
          action: "android.intent.action.MAIN"
          extra_string: "{{ extra_pairs }}"
```



## ESPHome (native API)

Besides the REST commands, Display Launcher can appear in Home Assistant as an ESPHome device. It is off by default. Turn it on in the control panel (the **ESPHome** button), copy the encryption key, and add the device in Home Assistant (**Settings > Devices & services**). Home Assistant then gets an app select, a Remote install sensor and a `launch_app` service, without the access code or the API token. The REST commands above keep working. See the [ESPHome guide](./docs/esphome.md).

The key is the only protection of the ESPHome port (6054, or the next free one), so keep it as private as the access code and the API token, and do not expose port 6054 to the internet.

## Troubleshooting

### Connection & Execution Errors

1. **REST Command Timeout / Failure**:
   Validate API reachability directly via terminal:
   ```bash
   curl -H 'Authorization: Bearer <token>' http://192.168.1.100:9091/api/apps
   ```
   - `401` with "Wrong API token": the token is wrong, was replaced or removed, or **New code** was pressed on the device. Make a new token and update `secrets.yaml`. Check that each entry starts with `Bearer `.
   - `401` with "Wrong access code": the code in the `X-Access-Code` header is wrong. Check `secrets.yaml` against the code on the device.
   - `403` with "Unrecognized Host header": the URL uses a hostname. Use the device's IP address.
   - `403` with "Remote install/uninstall is turned off": turn on **Remote install** on the device.
   - `429`: too many wrong access codes. Requests with the API token are not affected. Wait the number of seconds in `Retry-After`, then fix the code.
   - `400`: the request body is not valid. The `message` in the response says which field.
   - `404` with "App not found": the package is not installed on that device, or has no launcher activity. Check the package name against `GET /api/apps`.
   - `404` with "matching activity": the app has no activity for that action and data.
   - `405`: the call used the wrong method. Every `display_launcher_*` command is a `POST`.
   - `500`: the device could not start the app. Check the device log.
   - `202` on `display_launcher_uninstall_app` is normal. The dialog is open on the device and someone has to confirm it there.

2. **Enable Home Assistant Debug Logging**:
   Add to `configuration.yaml` to inspect outgoing HTTP request payloads:
   ```yaml
   logger:
     default: info
     logs:
       homeassistant.components.rest_command: debug
   ```

3. **App Does Not Reach Foreground**:
   Ensure Display Launcher is registered as the default Home activity on the target Android device.

4. **Intent Extras Unhandled**:
    - Verify parameter key case sensitivity.
    - Confirm target app explicitly checks intent extras on activity startup.
    - Verify via ADB:
      ```bash
      adb shell am start -n com.tpn.streamviewer/.MainActivity --es camera_name FRONTDOOR
      ```



## Complete Package Configuration

Save the unified configuration below to `packages/display_launcher.yaml` for modular integration:

```yaml
# Display Launcher Home Assistant Package
input_select:
  display_device:
    name: Target Display Device
    options:
      - Living Room (192.168.1.100)
      - Kitchen (192.168.1.101)
  display_app:
    name: Target Display App
    options:
      - Chrome (com.android.chrome)
      - YouTube (com.google.android.youtube)
      - Stream Viewer (com.tpn.streamviewer)
  camera_name:
    name: Camera Selection
    options:
      - FRONTDOOR
      - DRIVEWAY
      - BACKYARD

rest_command:
  display_launcher_launch_app:
    url: "http://{{ device_ip }}:9091/api/launch"
    method: POST
    content_type: "application/json"
    headers:
      Authorization: !secret display_launcher_api_token
    payload: '{"packageName":"{{ package_name }}"}'

  display_launcher_launch_intent:
    url: "http://{{ device_ip }}:9091/api/launch-intent"
    method: POST
    content_type: "application/json"
    headers:
      Authorization: !secret display_launcher_api_token
    payload: >-
      {
        "packageName": "{{ package_name }}",
        "action": "{{ action | default('android.intent.action.MAIN') }}",
        "data": "{{ data | default('') }}",
        "extra_string": "{{ extra_string | default('') }}"
      }

script:
  launch_display:
    alias: Launch Selected Display App
    sequence:
      - variables:
          device_raw: "{{ states('input_select.display_device') }}"
          app_raw: "{{ states('input_select.display_app') }}"
          device_ip: "{{ device_raw.split('(')[1].split(')')[0] }}"
          package_name: "{{ app_raw.split('(')[1].split(')')[0] }}"
      - action: rest_command.display_launcher_launch_app
        data:
          device_ip: "{{ device_ip }}"
          package_name: "{{ package_name }}"

  launch_camera_selected:
    alias: Launch Selected Camera View
    sequence:
      - variables:
          device_raw: "{{ states('input_select.display_device') }}"
          device_ip: "{{ device_raw.split('(')[1].split(')')[0] }}"
          camera: "{{ states('input_select.camera_name') }}"
      - action: rest_command.display_launcher_launch_intent
        data:
          device_ip: "{{ device_ip }}"
          package_name: "com.tpn.streamviewer"
          action: "android.intent.action.MAIN"
          extra_string: "camera_name:{{ camera }}"
```



## Additional Resources

- [Display Launcher REST API Reference](./API.md)
- [Home Assistant REST Command Integration](https://www.home-assistant.io/integrations/rest_command/)
- [Android Developer Intent Documentation](https://developer.android.com/reference/android/content/Intent)
