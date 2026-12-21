package com.opensab.cluster

/**
 * A page that only shows a reading, so repainting it a moment late confuses nobody.
 *
 * [BaseStateManager] spaces out the repaints of these pages, and of no others. Everywhere else a key
 * acts on what the page holds, and holding a repaint back would let the rider confirm something the
 * cluster is not showing yet: send another quick reply, call another contact, open the garage.
 *
 * Before declaring it, check that no key of the page depends on a value the rider has to read first.
 */
internal interface ReadoutPage : PageProvider
