package com.opensab.cluster

/**
 * A page whose content changes by itself and never because of a key, so repainting it a moment late
 * confuses nobody.
 *
 * [BaseStateManager] spaces out the repaints of these pages, and of no others. Everywhere else a key
 * acts on what the page holds, and holding a repaint back would let the rider confirm something the
 * cluster is not showing yet: send another quick reply, call another contact, open the garage.
 *
 * A page that shows the answer to its own keys does not qualify either, however fast it changes: the
 * volume and the music are mostly that, the answer can come late and from another app, and nothing
 * tells it apart from any other change.
 */
internal interface ReadoutPage : PageProvider
