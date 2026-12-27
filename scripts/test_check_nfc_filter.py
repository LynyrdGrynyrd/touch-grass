"""Fixtures based on aapt 35 XML tree and resource table formats."""

import unittest

from check_nfc_filter import check_tech, filter_path


LAUNCHER = '''E: activity (line=90)
  A: android:name(0x01010003)="com.andebugulin.nfcguard.ui.MainActivity"
  E: intent-filter (line=99)
    E: action (line=100)
      A: android:name(0x01010003)="android.nfc.action.TECH_DISCOVERED"
'''
META = '''  E: meta-data (line=109)
    A: android:name(0x01010003)="android.nfc.action.TECH_DISCOVERED"
    A: android:resource(0x01010025)=@0x7f130007
'''
RESOURCES = '''resource 0x7f130007 org.touchgrass.nfcguard:xml/nfc_tech_filter: t=0x03
  (string8) "res/es.xml"
'''


class NfcPackagingTest(unittest.TestCase):
    def test_shrunk_path(self):
        self.assertEqual(filter_path(LAUNCHER + META, RESOURCES), "res/es.xml")

    def test_action_alone_or_metadata_on_another_component_does_not_work(self):
        for xml in [LAUNCHER, LAUNCHER + "E: service\n" + META,
                    LAUNCHER.replace("E: action", "E: category") + META]:
            with self.subTest(xml=xml), self.assertRaises(ValueError):
                filter_path(xml, RESOURCES)

    def test_unrelated_xml_is_rejected(self):
        with self.assertRaises(ValueError):
            filter_path(LAUNCHER + META, RESOURCES.replace("nfc_tech_filter", "backup_rules"))

    def test_each_technology_is_an_alternative(self):
        items = ['E: tech (line=4)\n  C: "android.nfc.tech.' + name + '"\n'
                 for name in ("NfcA", "NfcB", "NfcF", "NfcV", "IsoDep", "MifareClassic", "MifareUltralight")]
        check_tech("".join("E: tech-list\n" + item for item in items))
        with self.assertRaises(ValueError):
            check_tech("E: tech-list\n" + "".join(items))
