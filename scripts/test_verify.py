"""Exercise verify.sh in an isolated checkout with fake Gradle and aapt."""

import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest


class VerifyTest(unittest.TestCase):
    def setUp(self):
        checkout = TemporaryDirectory()
        self.addCleanup(checkout.cleanup)
        self.root = Path(checkout.name)
        scripts = self.root / "scripts"
        scripts.mkdir()
        self.verify = shutil.copy(Path(__file__).with_name("verify.sh"), scripts)
        for test in ("test-device-preflight.sh", "test-check-update.sh"):
            (scripts / test).write_text("echo fixture >> checks\n")
        (scripts / "test_fixture.py").write_text(
            "import unittest\nfrom pathlib import Path\n"
            "class Fixture(unittest.TestCase):\n"
            "    def test_host(self):\n        Path('python-check').touch()\n"
        )
        gradle = self.root / "gradlew"
        gradle.write_text('#!/bin/sh\nprintf "%s\\n" "$@" > tasks\nexit "${GRADLE_EXIT:-0}"\n')
        gradle.chmod(0o700)
        self.sdk = self.root / "Android SDK"
        aapt = self.sdk / "build-tools/35.0.0/aapt"
        aapt.parent.mkdir(parents=True)
        aapt.write_text(
            '#!/bin/sh\n'
            '[ "$*" = "dump permissions app/build/outputs/apk/debug/app-debug.apk" ] || exit 2\n'
            'echo "$PERMISSIONS"\nexit "${AAPT_EXIT:-0}"\n'
        )
        aapt.chmod(0o700)

    def verify_exit(self, expected, *args, **env):
        settings = dict(PATH=os.environ["PATH"], ANDROID_HOME=str(self.sdk),
                        PERMISSIONS="android.permission.NFC")
        settings.update(env)
        result = subprocess.run(["bash", self.verify, *args], cwd=self.root / "scripts",
                                env=settings, capture_output=True, text=True)
        self.assertEqual(result.returncode, expected, result.stdout + result.stderr)

    def test_quick_only_requests_domain_tests(self):
        self.verify_exit(0, "quick", ANDROID_HOME="")
        self.assertEqual((self.root / "tasks").read_text().splitlines(), [":domain:test"])
        self.assertFalse((self.root / "checks").exists())

    def test_full_runs_host_suites_and_preserves_gradle_arguments(self):
        options = ["--offline", "--init-script", "my scripts/setup.gradle",
                   "--max-workers=4", "-PtouchGrassUnsigned"]
        self.verify_exit(0, "full", *options)
        self.assertEqual((self.root / "checks").read_text().splitlines(), ["fixture"] * 2)
        self.assertTrue((self.root / "python-check").exists())
        self.assertCountEqual((self.root / "tasks").read_text().splitlines(), [
            *options, "--continue", ":domain:test", ":app:testDebugUnitTest", ":app:lintDebug",
            ":app:assembleDebug", ":app:assembleDebugAndroidTest",
        ])

    def test_rejects_device_tasks_before_running_gradle(self):
        self.verify_exit(2, "full", ":app:connectedDebugAndroidTest")
        self.assertFalse((self.root / "tasks").exists())

    def test_failures_cannot_pass_packaging_check(self):
        for settings in (dict(GRADLE_EXIT="1"), dict(AAPT_EXIT="1"), dict(PERMISSIONS=""),
                         dict(PERMISSIONS="uses-permission: name='android.permission.INTERNET'")):
            with self.subTest(settings=settings):
                self.verify_exit(1, "full", **settings)


if __name__ == "__main__":
    unittest.main()
