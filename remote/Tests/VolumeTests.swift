import Foundation

@main
struct VolumeTests {
    static func main() {
        precondition(TVAddress.resolved("fe80::1", wifi: "en0") == "fe80::1%en0")
        precondition(TVAddress.resolved("fe80::1%en1", wifi: "en0") == "fe80::1%en1")
        precondition(TVAddress.resolved("192.168.1.5%en0") == "192.168.1.5")
        precondition(TVAddress.resolved("fd00::1%en0") == "fd00::1")
        precondition(TVAddress.resolved("Android.local", wifi: "en0") == "Android.local")
        for (key, code) in [(Key.volDown, 25), (.volUp, 24), (.mute, 164)] {
            let fields = pbParse(pbParse(key.tapMessage).sub(10)!)
            precondition(fields.int(1) == code && fields.int(2) == 3)
        }
        let normal = TVVolume(Data([0x92, 3, 4, 48, 100, 56, 22]))
        precondition(normal?.level == 22 && normal?.maximum == 100 && normal?.muted == false)
        let silent = TVVolume(Data([0x92, 3, 4, 48, 50, 64, 1]))
        precondition(silent?.level == 0 && silent?.muted == true)
        precondition(TVVolume(Key.volUp.tapMessage) == nil)
        precondition(TVVolume(Data([0x92, 3, 2, 48, 0])) == nil)
        print("Volume commands and TV feedback passed")
    }
}
