"""What the system and other apps may reach, and what Android requires of a default phone and SMS app."""

import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"
PACKAGE = "moe.dov.telesim"

manifest = ET.parse(ROOT / "AndroidManifest.xml").getroot()
app = manifest.find("application")
network = ET.parse(ROOT / "res/xml/network_security_config.xml").getroot()


def check(condition, message):
    if not condition:
        raise SystemExit(f"FAIL: {message}")


def component(tag, name):
    found = [x for x in app.findall(tag) if x.get(ANDROID + "name") == f"moe.dov.telesim.phonecontrol.{name}"]
    check(len(found) == 1, f"{name} is not declared")
    return found[0]


def names(node, path):
    return {x.get(ANDROID + "name") for x in node.findall(path)}


def schemes(node):
    return {x.get(ANDROID + "scheme") for x in node.findall("intent-filter/data")}


check(f'applicationId = "{PACKAGE}"' in (ROOT / "build.gradle.kts").read_text(), "unexpected package id")
for provider in app.findall("provider"):
    check(provider.get(ANDROID + "authorities").startswith(PACKAGE + "."), "a provider would clash with another app")

# Default phone app.
check(
    any(
        "android.intent.action.DIAL" in names(f, "action") and not f.findall("data")
        for f in component("activity", "MainActivity").findall("intent-filter")
    ),
    "ROLE_DIALER needs a plain ACTION_DIAL filter",
)
check(
    component("service", "TeleSIMInCallService").get(ANDROID + "permission") == "android.permission.BIND_INCALL_SERVICE",
    "only Telecom may bind the call service",
)
call_screen = component("activity", "CallScreenActivity")
check(
    call_screen.get(ANDROID + "showWhenLocked") == "true" and call_screen.get(ANDROID + "turnScreenOn") == "true",
    "an incoming call must show on the lock screen",
)

# Default SMS app.
for name, permission, action in (
    ("DefaultSMSReceiver", "android.permission.BROADCAST_SMS", "android.provider.Telephony.SMS_DELIVER"),
    ("DefaultMMSReceiver", "android.permission.BROADCAST_WAP_PUSH", "android.provider.Telephony.WAP_PUSH_DELIVER"),
    ("IncomingSMSReceiver", "android.permission.BROADCAST_SMS", "android.provider.Telephony.SMS_RECEIVED"),
):
    receiver = component("receiver", name)
    check(receiver.get(ANDROID + "permission") == permission, f"{name} would accept forged messages")
    check(action in names(receiver, "intent-filter/action"), f"{name} misses {action}")
respond = component("service", "RespondViaMessageService")
check(
    respond.get(ANDROID + "permission") == "android.permission.SEND_RESPOND_VIA_MESSAGE",
    "any app could send SMS through RespondViaMessageService",
)
for node in (component("activity", "LocalSMSActivity"), respond):
    check(schemes(node) == {"sms", "smsto", "mms", "mmsto"}, "ROLE_SMS needs all four schemes")

# Everything else stays private, unless the system must reach it.
exported = {
    x.get(ANDROID + "name").rsplit(".", 1)[1]
    for x in app
    if x.tag in ("activity", "service", "receiver", "provider") and x.get(ANDROID + "exported") == "true"
}
check(
    exported
    == {
        "MainActivity",
        "LocalSMSActivity",
        "DefaultSMSReceiver",
        "DefaultMMSReceiver",
        "IncomingSMSReceiver",
        "RespondViaMessageService",
        "TeleSIMInCallService",
        "BootReceiver",
        "SmsConfirmationAccessibilityService",
        "ShizukuProvider",
        "RootSMSCallbackProvider",
    },
    f"exported components changed: {sorted(exported)}",
)

check(
    app.get(ANDROID + "networkSecurityConfig") == "@xml/network_security_config",
    "the network security config is not used",
)
base = network.find("base-config")
check(
    base.get("cleartextTrafficPermitted") == "false" and not network.findall("domain-config"),
    "cleartext must stay forbidden for every host",
)
check([c.get("src") for c in base.iter("certificates")] == ["system"], "release builds may only trust system CAs")

print("Manifest checks passed")
