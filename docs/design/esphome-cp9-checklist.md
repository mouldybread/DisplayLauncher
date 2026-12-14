# ESPHome: manual checklist on a real TV and a real Home Assistant (CP9 of #38)

The automated tests run the real `aioesphomeapi` client against the server on the JVM, and on the
emulator on the final pull request. They cannot show what Home Assistant does. This checklist is the
part that needs a person, a real Android TV and a real Home Assistant. The final PR is ready for review
when every line is ticked, or has a note saying why it is not.

Fill in the results table at the end. Do not paste the key anywhere in it.

## Setup

- A debug build and then a release build of the branch, installed on the TV. Note which one each line
  was run with.
- The TV and Home Assistant on the same network. Home Assistant's version is written in the table.
- The control panel open in a browser: `http://<tv-ip>:9091`.
- Debug logging for the ESPHome integration turned on in Home Assistant, to read the API version:

  ```yaml
  logger:
    default: info
    logs:
      homeassistant.components.esphome: debug
      aioesphomeapi: debug
  ```

## Checks

### Turning it on

- [ ] ESPHome is off by default: the box says **Off** and Home Assistant does not list the device.
- [ ] **Turn on** shows **On, running**, the name and the port (6053, or the next free port).
- [ ] **Show** shows a 44 character key, and it disappears after 60 seconds.
- [ ] **Copy** puts the key on the clipboard without showing it, in the browser used here (plain HTTP).

### Discovery

- [ ] Home Assistant lists the device as discovered within a minute. If not, write down what the network
      is (Wi-Fi or Ethernet, same segment or not) and add it by IP address for the lines below.
- [ ] The name Home Assistant shows is: ______ . It matches the name in the box: yes / no.
      If it is wrong or discovery fails on a normal network, open a follow-up issue for a custom mDNS
      responder. Do not build it in #38.

### Adding and the API version

- [ ] Adding the device with the key works.
- [ ] The API version in the debug log is 1.19. The firmware shown on the device page is ESPHome
      2026.11.3. If the version differs, fix `EXPECTED_API_VERSION` and the design note.
- [ ] The device page shows the Launch app select, the Remote install sensor and no other entity.

### Entities and the service

- [ ] Choosing an app in the select launches it on the TV.
- [ ] The select's state shows as unknown, and choosing the same app again launches it again.
- [ ] The Remote install sensor is off. Turn **Remote install** on in the overlay on the TV: the sensor
      turns on within a few seconds. Turn it off again.
- [ ] The service `launch_app` launches an app with `package_name`, including an app whose name is the
      same as another one's. A package name that is not installed does nothing and does not break the
      connection.

### Changes while connected

- [ ] Install an app on the TV: within about 10 seconds Home Assistant reconnects and the select has the
      new app, and the device keeps its entities (no "unavailable" leftovers).
- [ ] Remove an app: the same, and the option is gone.
- [ ] Install several apps in a row: Home Assistant reconnects about once.

### Keys

- [ ] A wrong key (change one character when adding the device) is refused, and Home Assistant says the
      key is wrong.
- [ ] **Regenerate key**: the first press asks, the second within 3 seconds saves a new key. Home
      Assistant is disconnected, cannot connect with the old key, and connects once it is given the new key (or after the device is removed and added again). The box said how many clients were disconnected.

### Restarts and the network

- [ ] Force-stop and start the app: the device returns in Home Assistant without being added again.
- [ ] Restart Home Assistant: the device returns by itself.
- [ ] Change the network (unplug Ethernet and use Wi-Fi, or the other way round): the device returns in
      Home Assistant, and the mDNS record follows (the discovered address is the new one).
- [ ] Restart the TV with ESPHome on: the server starts again after boot.

### Turning it off, and a release build

- [ ] **Turn off**: the device becomes unavailable in Home Assistant, and it is no longer discovered.
- [ ] With a release build, repeat adding the device with the key and one launch. Plaintext is refused
      (the interop test covers this; here it is enough that the encrypted connection works).

## Results

| Item | Value |
|---|---|
| Date | |
| Tester | |
| Home Assistant version | |
| TV model and Android version | |
| Build (debug or release) | |
| Name Home Assistant showed | |
| API version in the log | |
| Lines not ticked, and why | |
