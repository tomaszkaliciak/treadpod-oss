import unittest

from treadpod_pod import protocol
from treadpod_pod.pod import Pod

SIX_MPH = 6.0 * protocol.METERS_PER_SECOND_PER_MPH


class ProtocolTests(unittest.TestCase):
    def test_measurement_matches_the_ios_encoder(self):
        # Same case as the iOS RSCMeasurementTests: 6 mph, cadence 170, 1234.5 m.
        data = protocol.encode_rsc_measurement(SIX_MPH, 170, 1234.5)
        self.assertEqual(data.hex(), "02af02aa39300000")

    def test_measurement_clamps(self):
        data = protocol.encode_rsc_measurement(1000, 300, -5)
        self.assertEqual(data.hex(), "02ffffff00000000")

    def test_decodes_set_speed(self):
        command = protocol.decode_command(protocol.encode_set_speed(SIX_MPH))
        self.assertIsInstance(command, protocol.SetSpeed)
        self.assertAlmostEqual(command.meters_per_second, SIX_MPH, places=2)

    def test_rejects_malformed_commands(self):
        for data in [b"", b"\x01", b"\x01\x00", b"\x01\x00\x00\x00", b"\x02", b"\x02\x00", b"\x7f"]:
            self.assertIsNone(protocol.decode_command(data), data.hex())

    def test_state(self):
        data = protocol.encode_state(True, SIX_MPH, 1234.5)
        self.assertEqual(data.hex(), "0101af0239300000")

    def test_decodes_set_incline(self):
        self.assertEqual(protocol.decode_command(bytes.fromhex("021900")), protocol.SetIncline(2.5))
        self.assertEqual(protocol.decode_command(protocol.encode_set_incline(-1)), protocol.SetIncline(-1.0))
        # Same bytes as the iOS PodInclineTests.
        self.assertEqual(protocol.encode_set_incline(2.5).hex(), "021900")

    def test_state_with_treadmill(self):
        data = protocol.encode_state(True, SIX_MPH, 1234.5, treadmill_subscribed=True)
        self.assertEqual(data.hex(), "0103af0239300000")

    def test_treadmill_data(self):
        # 6 mph = 9.656 km/h, 1234.5 m, 5 % grade (ramp 2.86 degrees).
        data = protocol.encode_treadmill_data(SIX_MPH, 1234.5, 5.0)
        self.assertEqual(data.hex(), "0c00c603d20400" + "3200" + "1d00")

    def test_control_point(self):
        self.assertEqual(protocol.control_point_response(b"\x00"), bytes([0x80, 0x00, 0x01]))
        self.assertEqual(protocol.control_point_response(bytes([0x03, 0x32, 0x00])), bytes([0x80, 0x03, 0x02]))
        self.assertIsNone(protocol.control_point_response(b""))

    def test_short_uuid(self):
        self.assertEqual(protocol.short_uuid(protocol.RSC_SERVICE), "1814")
        self.assertEqual(protocol.short_uuid(protocol.RSC_MEASUREMENT), "2A53")
        self.assertEqual(protocol.short_uuid(protocol.CONTROL_SERVICE), protocol.CONTROL_SERVICE)

    def test_normalizes_short_uuids(self):
        self.assertEqual(protocol.normalize_uuid("2A53"), protocol.RSC_MEASUREMENT)
        self.assertEqual(protocol.normalize_uuid(protocol.CONTROL_COMMAND.upper()), protocol.CONTROL_COMMAND)


class PodTests(unittest.TestCase):
    def test_ten_minutes_at_six_mph_is_one_mile(self):
        pod = Pod()
        pod.apply(protocol.SetSpeed(SIX_MPH))
        for _ in range(600):
            pod.advance(1.0)
        self.assertAlmostEqual(pod.total_distance_meters, 1609.344, places=3)

    def test_cadence_follows_speed(self):
        pod = Pod()
        self.assertEqual(pod.cadence, 0)
        pod.apply(protocol.SetSpeed(SIX_MPH))
        self.assertEqual(pod.cadence, 170)

    def test_long_gaps_are_capped(self):
        pod = Pod()
        pod.apply(protocol.SetSpeed(1.0))
        pod.advance(30)
        pod.advance(-5)
        self.assertEqual(pod.total_distance_meters, 2.0)

    def test_incline_is_limited(self):
        pod = Pod()
        pod.apply(protocol.SetIncline(40))
        self.assertEqual(pod.incline_percent, 15.0)
        pod.apply(protocol.SetIncline(-3))
        self.assertEqual(pod.incline_percent, 0.0)

    def test_speed_is_limited(self):
        pod = Pod()
        pod.apply(protocol.SetSpeed(50))
        self.assertEqual(pod.meters_per_second, 10.0)


if __name__ == "__main__":
    unittest.main()
