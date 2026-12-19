# PC Live Stream over USB

[🇹🇷 Türkçe](PC_LIVE_STREAM_TR.md) · [Back to README](../README.md)

## What it does

OpenVCam receives a live video feed from your computer over USB. Use it to preview a desktop window, an OBS scene, a camera connected to the PC, or video processed by an app such as Deep-Live-Cam. The feed appears in Studio and can replace the preview in compatible Camera2/CameraX apps within your LSPosed/Vector scope. Use it for demos or testing you are authorized to perform. It does not send audio, replace the microphone, or register a new system-wide camera device.

```text
PC video source → FFmpeg sender → ADB reverse over USB → OpenVCam Studio
                                                      → scoped camera app
```

## Requirements

- An OpenVCam build with the **PC Live Stream** control. A release without that control does not support this guide.
- A USB data cable, USB debugging enabled, and the computer authorized on the phone.
- On Linux: Python 3 (no Python packages needed), `adb`, and FFmpeg with `libx264`. Check with `adb devices -l` and `ffmpeg -encoders | grep libx264`.
- For use in a camera app: a working LSPosed/Vector installation, OpenVCam enabled, and that app in module scope. Studio preview alone does not require adding another app to scope.

## First run: test pattern

From the root of the OpenVCam repo:

```sh
python3 tools/openvcam_bridge.py --test-pattern
```

1. Open **OpenVCam → Studio → PC Live Stream**. Wait for **USB stream connected** and look for the moving pattern.
2. For a scoped camera app, leave OpenVCam's main output toggle on. Force-stop and reopen the target app after the feed connects; begin by testing its preview.
3. Stop the sender with `Ctrl+C`. Studio returns to waiting; a redirected camera preview clears rather than freezing on the last frame. Switch off **PC Live Stream** and reopen the target camera if you want to return to the physical camera.

## Choose a PC source

| Source | How to use it |
| --- | --- |
| Linux webcam or virtual camera | Find the capture node with `v4l2-ctl --list-devices`, then pass `--device /dev/videoN`. |
| OBS on KDE/GNOME Wayland | Add a PipeWire screen/window capture source, select only the window or display you want to share, start **OBS Virtual Camera**, then pass its V4L2 device to the sender. `--x11` cannot capture native Wayland windows. |
| X11 display or region | Use `--x11` from the desktop session. For a region, set `--display` with an offset and pass `--size`. |
| File or custom FFmpeg input | Use `--ffmpeg-input` with quoted input arguments. Use `-re` to stream a local video at playback speed. |
| Deep-Live-Cam | Open its Live view and enable **Virtual camera output**. In the configured setup this writes I420 video to `/dev/video20`. |

```sh
# Webcam / OBS (replace videoN with the capture node)
python3 tools/openvcam_bridge.py --device /dev/videoN

# X11 region at x=100, y=100
python3 tools/openvcam_bridge.py --x11 --display :0.0+100,100 --size 1280x720

# A looping local file
python3 tools/openvcam_bridge.py --ffmpeg-input='-re -stream_loop -1 -i sample.mp4'

# Configured Deep-Live-Cam output
python3 tools/openvcam_bridge.py --device /dev/video20 --input-format yuv420p --size 1280x720
```

## Experimental: hybrid camera on the same phone

Only use this if the **same phone** sends its physical camera to the PC and receives the PC feed back into a camera app. scrcpy and the camera app cannot share one physical lens on the tested device. Use opposing lenses:

| scrcpy input | Lens opened in the target camera app | OpenVCam hybrid setting |
| --- | --- | --- |
| Front | Rear | Back |
| Rear | Front | Front |

1. Start scrcpy using the desired lens at **720p / 30 FPS**. For example: `scrcpy --video-source=camera --camera-facing=front --camera-size=1280x720 --camera-fps=30 --no-playback --no-window --v4l2-sink=/dev/video10`. This example assumes `/dev/video10` is a provisioned Linux loopback device and nothing else is writing to it.
2. Use that capture as input to your PC app. If using the configured Deep-Live-Cam setup, select `/dev/video10` there and send its `/dev/video20` output back using the command above. For a direct test without processing, pass `/dev/video10` straight to the OpenVCam sender instead.
3. On the phone, go to **Settings → Experimental features → Hybrid camera (front + rear)** and select the lens the target app should use. Manually select that same lens **in the target app**. The OpenVCam option is a filter, not a physical lens switch; it does not configure scrcpy.

Both opposite-lens combinations were verified at 720p/30 FPS on the Nothing A063 using direct scrcpy return. Results vary by device and camera app. The full Deep-Live-Cam processing chain was not tested in that two-lens configuration. If the second lens cannot open, use a PC camera or another phone as the input.

## Troubleshooting and transport details

- **ADB cannot see the phone:** Check the cable, approve USB debugging, and look for `device` (not `unauthorized`) in `adb devices -l`. With multiple devices, launch the sender with `ANDROID_SERIAL=<serial>`.
- **Studio keeps waiting:** Leave the sender running. After unplugging USB, restart it so that it recreates the reverse mapping. Check the terminal for FFmpeg errors. For V4L2, `v4l2-ctl -d /dev/videoN -D` should show capture capabilities once the producer is running.
- **Studio works but the target camera does not:** Check LSPosed scope, the main toggle, the hybrid lens filter, and whether scrcpy is holding the same physical lens. Reopen the target after Studio connects. Preview support does not guarantee photo/video recording or compatibility with every camera mode.
- **`ADB reverse ... already exists`:** Stop the other sender first. If you deliberately manage the mapping yourself, use `adb reverse localabstract:openvcam_usb tcp:27183` and launch with `--no-adb`. Remove only your own mapping using `adb reverse --remove localabstract:openvcam_usb` when done.
- The sender listens on **PC loopback only**, defaults to `127.0.0.1:27183`, and supports one receiver at a time. It sends **H.264 at 640×360 / 24 FPS** in the OVC1 framing protocol. Android connects to `localabstract:openvcam_usb` via ADB; no Wi-Fi IP or publicly exposed port is needed. The sender normally removes its own mapping on shutdown.
