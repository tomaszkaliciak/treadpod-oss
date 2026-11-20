"""Builds the "Open COROS" shortcut bundled with TreadPod.

The shortcut opens the COROS app (which starts the watch's live heart-rate stream),
waits 15 seconds, then returns to TreadPod.

    python3 tools/make_open_coros_shortcut.py /tmp/unsigned.shortcut [your.bundle.id]
    shortcuts sign --mode anyone --input /tmp/unsigned.shortcut \
        --output "TreadPod/Resources/Open COROS.shortcut"

The bundle ID defaults to TREADPOD_BUNDLE_ID's default in Config/Base.xcconfig. Pass yours if you
changed it, so the shortcut returns to your build.

The imported shortcut takes its name from the file name, which must match
CorosAppLauncher.shortcutName.
"""
import plistlib
import sys
import uuid

COROS_BUNDLE_ID = "com.coros.coros"  # App Store id 1277625343
TREADPOD_BUNDLE_ID = sys.argv[2] if len(sys.argv) > 2 else "com.example.treadpod"
WAIT_SECONDS = 15


def open_app(bundle_id, name):
    return {
        "WFWorkflowActionIdentifier": "is.workflow.actions.openapp",
        "WFWorkflowActionParameters": {
            "UUID": str(uuid.uuid4()).upper(),
            "WFAppIdentifier": bundle_id,
            "WFSelectedApp": {"BundleIdentifier": bundle_id, "Name": name},
        },
    }


workflow = {
    "WFWorkflowClientVersion": "2607.0.2",
    "WFWorkflowMinimumClientVersion": 900,
    "WFWorkflowMinimumClientVersionString": "900",
    "WFWorkflowHasShortcutInputVariables": False,
    "WFWorkflowIcon": {"WFWorkflowIconStartColor": 4282601983, "WFWorkflowIconGlyphNumber": 59511},
    "WFWorkflowImportQuestions": [],
    "WFWorkflowInputContentItemClasses": [],
    "WFWorkflowOutputContentItemClasses": [],
    "WFWorkflowTypes": [],
    "WFQuickActionSurfaces": [],
    "WFWorkflowActions": [
        open_app(COROS_BUNDLE_ID, "COROS"),
        {
            "WFWorkflowActionIdentifier": "is.workflow.actions.delay",
            "WFWorkflowActionParameters": {"UUID": str(uuid.uuid4()).upper(), "WFDelayTime": WAIT_SECONDS},
        },
        open_app(TREADPOD_BUNDLE_ID, "TreadPod"),
    ],
}

with open(sys.argv[1], "wb") as f:
    plistlib.dump(workflow, f, fmt=plistlib.FMT_BINARY)
