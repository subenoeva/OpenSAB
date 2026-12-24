import SABProtocol
import Testing

@testable import OpenSAB

struct CockpitMenuTests {
  @Test func carouselAndMenuReturn() {
    var menu = CockpitMenu()
    #expect(menu.focus == .weather && !menu.isOpen)
    menu.press(.previous)
    #expect(menu.focus == .weather && !menu.canPress(.previous))
    menu.press(.next)
    menu.press(.next)
    menu.press(.next)
    #expect(menu.focus == .music && !menu.canPress(.next))
    menu.press(.previous)
    menu.press(.select)
    #expect(menu.focus == .navigation && menu.isOpen)
    menu.press(.back)
    #expect(!menu.isOpen && menu.focus == .navigation)
    menu.press(.back)
    #expect(menu.focus == .navigation)
  }

  @Test func sampleAnnouncements() {
    var menu = CockpitMenu()
    for feature in [CockpitMenu.Feature.weather, .navigation] {
      #expect(menu.focus == feature)
      menu.press(.select)
      let first = menu.sample.title
      for _ in 0..<3 {
        menu.press(.select)
        #expect(menu.announcement == menu.sample.announcement && menu.announcement != "")
        menu.advanceExample()
        #expect(menu.announcement == nil)
      }
      #expect(menu.sample.title == first)
      menu.press(.select)
      menu.press(.menu)
      #expect(!menu.isOpen && menu.announcement == nil)
      menu.press(.next)
    }
  }

  @Test func playbackAndVolume() {
    var menu = CockpitMenu()
    menu.press(.next)
    menu.press(.next)
    menu.press(.select)
    #expect(menu.nextExample == nil)
    menu.press(.back)
    #expect(menu.playing && menu.isOpen)
    let track = menu.sample.title
    menu.press(.select)
    #expect(menu.sample.title != track)
    for _ in 0..<15 { menu.press(.previous) }
    #expect(menu.volume == 10)
    #expect(!menu.canPress(.previous) && menu.canPress(.next))
    for _ in 0..<15 { menu.press(.next) }
    #expect(menu.volume == 0)
    #expect(menu.canPress(.previous) && !menu.canPress(.next))
    menu.press(.previous)
    #expect(menu.volume == 1)
    menu.press(.menu)
    #expect(menu.playing && !menu.isOpen && menu.focus == .music)
    menu.press(.select)
    menu.press(.back)
    #expect(!menu.playing)
    #expect(CockpitMenu().volume == 5)
  }
}
