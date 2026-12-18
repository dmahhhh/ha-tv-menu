# Menu extensions

Label entities with `tv_menu` (or the configured menu label) to include them in the TV menu. Add `tv_favorite` to selected entities to pin them. The home page groups entities by type. The QR-code setup page links to an entity editor where you can change the display name, icon, favorite order and favorite count (default 3, 1–20). Edits are local to the TV.

The editor also decides what the menu shows: tick entities for the menu, mark favorites with the star, and the app sets or removes the labels in Home Assistant when you save. Other labels of an entity are left alone. This needs a token of an administrator; entities without a unique ID cannot be labelled.

Menu label and favorites label are chosen per TV, in the editor (existing or new label) or with the MQTT entities "Menu label" and "Favorites label". TVs with the same label share their selection; with several TVs, give each one its own labels (e.g. `tv_menu_bedroom`, `tv_favorite_bedroom`).

- Select/input_select: left/right cycles options, OK opens the option picker.
- Climate: left/right adjusts the supported target, OK opens the HVAC mode picker.
- Number/input_number: left/right adjusts by the configured step.
- Camera: OK opens a preview. The HA camera proxy is used by default. Set an optional Frigate camera name to use the configured Frigate server directly. Back closes the preview; the configured doorbell timeout also applies. Actual doorbell events take priority and only the doorbell popup can open the configured lock.

The doorbell preview uses native JPEG decoding and Frigate's multipart MJPEG API (5 FPS / 360 px), avoiding Fire TV WebView video compositing. Frigate's MJPEG endpoint adds processing load, so previews are intended for short on-demand viewing. The HA camera proxy depends on the camera integration.

## MQTT notifications

Enable notifications in the discovered HA device. Publish a non-retained JSON message to `hamenu/notify` (all TVs) or the per-device topic shown in the diagnostic sensor.

```yaml
action: mqtt.publish
data:
  topic: hamenu/notify
  retain: false
  payload: >-
    {"title":"Laundry finished","message":"The dryer is ready.","duration":10,"icon":"dryer","position":"top_right","color":"#8DBDFF","sound":false,"pause":false}
```

Optional fields: `image_url` (HTTP/S still image), `duration` (2–120 seconds), `position` (top_right/top_left/bottom_right/bottom_left/center), `icon`, `color` (#RRGGBB), `sound`, and `pause`. Notifications do not take focus, are not queued or retained, and are suppressed when the screen is off or the doorbell/camera popup is visible.

The original application ID, MQTT identity and upstream update mechanism are unchanged.
