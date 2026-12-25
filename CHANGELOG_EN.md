# Changelog

## 1.4.4 (in development, unreleased)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### Changes

- New per-tab shared cooldown for position teleports: right-click a tab to set its cooldown (0 = disabled) — using any point in the tab puts the whole tab on cooldown; a teleport point's own cooldown decides how long that point has to wait (local takes priority)
- Shop history screens (sale / claim / prize records) no longer repeat the shop name on every row (it is already in the title) and show just "→ player name"; the hover tooltip still shows the full info
- Position teleport hover window now shows "Visits" (counts successful coordinate teleports; command teleports are not counted or shown)
- New "Mine" filter button at the top-right of the position teleport screen: shows only teleport points you applied for in the current tab (stays on across tabs, click again to turn off, resets when reopening the screen)
- New search box in Transaction History, All Transaction History and shop history screens (player / item / Pokémon name); All Loans now has a player-name search
- Auctions now announce in chat when half of their duration is left and again at one fifth remaining (once per stage, seller excluded; auctions of 5 minutes or less are not announced)
- "Auction durations (min)" in the auction config is normalized on save: each tier clamped to 5–10080 minutes (5 min – 7 days), deduplicated and sorted ascending, up to 8 tiers

### Fixes

- Fixed teleport point edit requests without a newly picked image resetting the icon to the default (the existing icon is kept now)

## 1.4.3 (released)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### New Features

- **Fusionmon fusion marker**: fused Pokémon show a fusion badge on the bottom-left corner of their icon in Pokémon lists, and a violet ∞ beside the name in hover windows, dialogs and chat announcements (requires the Fusionmon mod)

### Changes

- New "Per-trade counted cap" setting in the Meowth Bank config (default 200,000, 0 = unlimited): caps how much a single trade can count toward the borrowing limit, preventing high-price wash trades from inflating credit
- Photo showcase cooldown is now its own setting (default 60 s): sending a photo to chat no longer shares the cooldown with Pokémon / item / ID card showcases (still 10 s)

### Fixes

- Fixed a false "Market data save failed" alert when no data actually changed (gacha prizes kept in Pending Claims, claiming nothing, or deleting blacklist / price-limit / shop-snapshot entries that did not exist)
- Fixed the local photo album still showing / writing the previous account's data after switching accounts in-game (it now reloads using the new account's UUID)

## 1.4.2 (released)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### Changes

- Playtime is now always displayed in hours and minutes instead of days
- The local photo album is now stored per account UUID, so multiple accounts sharing one client no longer mix their photos; existing photos migrate to the first account that opens the album after upgrading
- Quick commands are now stored on the server per player (per world save in singleplayer), so they survive client updates and device changes; previously bound commands are migrated automatically on first join

### Fixes

- Fixed item names in item gacha announcements not being hoverable in chat

## 1.4.1 (released)

### Changes

- Market payouts are now automatic: sellers and refund recipients receive money instantly while online, and offline earnings are claimed automatically on login; amounts that do not fit your inventory stay in the pending balance for manual claiming
- Auction owners are notified of each new bid while online
- Gacha announcements now use "[shop name]" as the prefix, matching purchase and claim
- Owner-only commands for clearing suspicious marks moved to `/market peekmarkowner clearother|clearall`

### Fixes

- Clicking "Save" in the album detail with no changes no longer rewrites files or shows a message
- Fixed a compatibility issue with certain client mods where the "press U to exit spectating" hint could show through the button tooltip in the spectating HUD (the hint is now hidden while Alt is held)
- Fixed a server crash on NeoForge when saving permission nodes
- Command suggestions now refresh immediately after permission changes; no rejoin needed
- Fixed the buy/edit dialog open and close animations starting from the pre-search cell position in custom NPC shops
- Fixed species search and candidate lists only including implemented species

## 1.4.0 (released)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### New Features

- **Teleport**: a new Teleport panel — dimension teleports, custom teleport points (coordinates or commands), creating / renaming / deleting categories, per-point cooldowns, custom icons, player requests with owner review (unread badges on the request tabs, plus a login reminder for players with review permission), per-category dimension limits, and players can request edits to their own points
- **Spectating HUD button row**: night vision, possess, and broadcast buttons while spectating (hold Alt to unlock the mouse)
- **Photo editing**: brush / eraser / stickers / line / circle / ellipse / color picker / undo on the photo confirm screen; stickers include built-in stickers and creative-inventory item icons
- **Photo tipping**: chat photos can be tipped in the primary currency or RP; tips go to transaction history and the RP audit ledger
- **Photo credit**: photos can carry a credit; tips go to the credited player; photos that received tips can no longer drop the credit, and photos credited to someone else cannot be edited
- **Local photo album**: save / view / edit / send / delete photos locally, with a running tip total; chat photos can be saved to the album; photos sent to chat are auto-saved to the album
- **Playtime**: the Online Players panel and Player Overview show total playtime on this server; Player Overview can sort by playtime
- **Gacha shop**: a third mode for custom NPC shops — tiered prize pools (all-species / all-items checklists, weights, forms, item groups, held items), single and ten draws, spin and celebration animations, shiny / alpha chances, per-tier announcements, per-tier colors (grid preview and item-count range in tier rows, and a tier-odds overview at the top of the gacha shop), draw history, prizes granted via Pending Returns
- **Claim shops: "claim once only"**: a claim period of 0 means each player can claim only once (starter packs)
- **altfusion fusion mark badge**: Pokémon with the `altfusion` fusion mark show the mark icon at the bottom-right corner of their icon in Pokémon lists (requires the altfusion mod)
- **Owner kill switches**: two new server config switches, Teleport and Camera / Album (on by default)

### Changes

- Non-owner staff can no longer spectate the server owner
- The player you are spectating is highlighted in green in the Online Players panel (X) — a client-side-only hint so you can tell your current target while switching
- Capture coordinates are now stored with the photo
- New Favorites tab in the sticker picker
- Switch between first / third person while framing; the view is locked once the shutter is pressed
- Owners can clear suspicious marks with `/market peekmark clearother` / `clearall`

### Fixes

- A chat photo hover and the photo confirm screen could occasionally blank each other's previews
- Hovering a chat photo broadcast whose photo had been cleaned up left an empty picture frame
- Prices in the item market / admin item grid were truncated far too short
- While possessing a player, a far teleport by the target left the viewer with only sky
- Using `/tp` on yourself while possessing pulled you back silently and broke the UI state
- The Player Overview tooltip jumped up and down while moving the mouse within the same row

## 1.3.9 (released)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### New Features

- **Quick Actions now has 8 quick-command buttons**: four on each side of the ID card (2×2). An unbound slot shows a plus button; **left-click it to bind a command** (optionally with a short button label; if left empty, the first word of the command is shown). Once bound, **left-click runs it** exactly as if you typed the command in chat and pressed Enter — **permissions are still enforced by the server**, with nothing extra allowed — and **right-click edits** it (confirming with the command empty clears the binding). Quick commands do **not** use the showcase cooldown, and bindings are stored client-side, so no server upgrade is needed
- **Quick Actions now has a camera button (photo sharing)**: it sits above the gap between the Pokémon and item boxes. Clicking it opens a viewfinder (corner markers; move the mouse to look around, scroll to zoom), **left-click takes the photo, right-click exits**, and the whole HUD is hidden so photos contain no UI. Afterwards you can name the photo, choose whether to show the capture coordinates, and send it to chat — other players hovering the broadcast see the photo (click to pin). Photos are stored on the server and stay viewable after restarts; the oldest are cleaned up past 7 days / 20 per player / 500 per server. Photos count as showcases and share the showcase switch and cooldown; server owners can turn photo sharing off with `photoEnabled` (on by default — players can still take and preview photos)

### Fixes

- **Spectator disguise fixes for peeking**: peeking staff used to be treated as if in survival by their own client (could not pass through walls, saw their own equipment), and two staff spectating at the same time could see each other's armor floating around (vanilla spectators render no armor, capes or held items); the disguise now only applies to regular players — the peeker and other staff always see the real spectator state (can fly through walls, translucent head + name, no equipment), while regular players still get the disguised entry; gaining or losing the Player Overview permission takes effect immediately, with no need for the peeker to re-enter spectating
- **Hovering a shared Pokémon preview in chat: the held item (e.g. Exp. Share) rotated with the mouse while the Pokémon's head stayed still**: chat previews no longer follow the mouse at all (head and held item stay put); hover previews in lists / the bank are unchanged
- **After a player relogged with a new skin, avatars in trade screens and the "Online Players" panel kept the old skin**: the change now appears on the next frame — no client restart needed (offline players behave as before)
- **Marking a player in hold mode: the reason field picked up repeated "x" characters from the still-held key, and releasing it lost the selection**: right-clicking a player (suspicious button shown) and having the reason dialog open now suspend the release-to-close behavior, so the key can be released before typing; once the mark session ends (submit / cancel / right-click to deselect) the screen closes normally if the key is not held, and a held quick-actions key no longer types repeat characters into the dialog

## 1.3.8 (released)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### New Features

- **"Online Players" panel in Quick Actions now supports "suspicious marks"**: right-click a player row and their avatar becomes a suspicious button; click it to enter a reason (optional) and mark the player. Marked players show a warning icon left of their avatar (with a count badge when two or more people have marked them), visible to everyone with the Player Overview permission; the hover tooltip shows the dimension and lists every mark (who, when, and the reason). Each permission member stores their own mark independently: the button's selected state only reflects your own mark, clicking it removes yours, and marks from others are untouched. Player Overview (when sorted by name) also shows the mark at the end of the row, with all markers and times in the hover tooltip; its sort dropdown gained a "Mark" filter (icon + label) that shows only marked players. Marks are saved on the server and survive restarts. Commands are also available: `/market peekmark <player> [reason]` to mark (works for offline players too; reason optional; running it again replaces your own previous mark) and `/market peekmark clear <player>` to remove your own mark

### Changes

- **Clearer message when teleporting to another dimension while spectating**: it now says you were moved back to where you started and need to run the teleport again (previously it only said spectating had ended, so seeing the teleport succeed and then being pulled back looked like the teleport had failed)
- **The six IV fields for RP Shop / custom NPC shop Pokémon are now a lower bound (≥)**: filling 20 means that stat is generated between 20 and 31 (previously fixed at 20); existing offers keep their fixed values unless edited and saved
- **Quick Actions "Online Players" panel: hovering a row now shows the dimension that player is in** (clicking to spectate is unchanged)
- **Switching spectate targets no longer sends you back to your original spot first**: switching to another player in the same dimension now teleports you straight to the new target (previously it ended the old session, moved you back, then started the new one, which looked like an extra teleport)
- **The spectating player no longer appears as a spectator in the tab list**

### Fixes

- **Offline players without a cached name showed as a raw UUID in Player Overview**: names are now recovered from online snapshots, auctions, buy orders and bans; if a name still cannot be found it shows "Unknown player", and the full UUID is still visible in the hover tooltip
- **Hovering a shared Market ID Card in chat showed the sharer's model without their equipment (armor etc.) when they were far away or offline**: the model now wears the four pieces captured at share time; whether armor is visible still follows the accessory mod (e.g. Accessories) settings
- **Clicking "Spectate" on a NeoForge server crashed the server**

## 1.3.7 (released)

⚠ **Client and server must be upgraded together** (this version adds a new network payload).

### New Features

- **Player Overview can now spectate players**: when sorting by player name, online players who aren't in spectator mode show a Spectate icon button at the end of their row (hover for a hint; staff who are already spectating don't show it). Clicking it puts you in spectator mode next to the target, where you can watch freely, and clicking the target attaches your camera to theirs. The target is never notified
  - **Spectating only works within the same dimension**: if the target is in another dimension spectating will not start and the message names that dimension; if either player leaves the other's dimension mid-session, spectating ends and restores you (with different messages for the target leaving vs. you leaving), instead of leaving you stuck at the portal like vanilla spectator mode (a known vanilla issue)
  - Commands: `/market peek <player>` to start, `/market peek stop` to stop
  - While spectating, a hint above the hotbar says "Press U to stop spectating"; pressing it ends spectating exactly like `/market peek stop`. The key can be changed in Controls
  - Players with the Player Overview permission (including the server owner) see an "Online Players" panel when they open Quick Actions (default X): it lists the online players you can spectate (spectator-mode players are hidden); click one to spectate them directly (the same as the Spectate button in Player Overview). The panel slides in from the right and slides back out on close, refreshing as players join or leave
  - Moving more than **64 blocks** away from the target pulls you back next to them (so spectating can't be used to fly around the map; free observation within 64 blocks still works, and a target who runs or teleports away can't shake you)
  - Spectating shares the Player Overview permission node; your inventory and XP are untouched. If you disconnect or the server crashes while spectating, your position and game mode are restored on your next login
- **Owners can now reset a claim shop's claim period immediately**: `/market shop cooldown <id> reset` now clears every player's claim records on claim-mode shops (the message says everyone can claim again; normal purchase shops are unchanged), and the shop detail screen for claim shops gained a "Reset claims" button with confirmation

### Changes

- **RP recharge orders no longer have player commands**: `/market points shop create/paid/cancel` were removed; players create, mark paid, and cancel orders from the RP shop screen. The admin `list/confirm/reject/purge` commands remain (`points.order` permission node)
- **Saves after trades and claims now only write the data involved**: every trade / claim used to trigger a full save of every dimension three seconds later (chunks, entities and player data), which spent extra server-thread time on busy servers; now only player data and market state are written, leaving chunks and entities to the game's regular autosaves
- **The "Quick Showcase (hold)" key binding is now "Quick Actions"**: the key supports both hold and press-once modes, and it is now also the entry point for quick spectating, so the old name was inaccurate

### Fixes

- **Hovering a shared Market ID Card in chat showed the player without their second skin layer (hat / jacket / sleeves / pants)**: it now follows the sharer's own skin customization settings (a disabled cape stays hidden)
- **Hovering a shared Market ID Card in chat drew the player's name / title above the model**: name / title labels are no longer drawn on the ID card model (world name tags are unaffected)
- **The Pokédex status and "Illegal" corner badges on RP shop / custom shop grid cells were too large and sat on the cell border**: their size was derived from the whole cell instead of the Pokémon icon and they were drawn from the cell's outer edge; they now scale with the icon like everywhere else and are inset past the border

## 1.3.6 (released)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### New Features

- **Stats chart in hover tooltips (server config, off by default)**: when the owner turns it on in
  Server Config, hover tooltips across the Pokémon Market, Auction House,
  admin screens, and the listing / auction-create / pending-return selection screens show a stat hexagon

## 1.3.5 (released)

### New Features

- **The balance HUD can show your bank deposit**: a new "Show bank deposit balance" toggle in the entry settings (on by default); when on, the HUD shows your Meowth Bank deposit as an extra row between the main currency and RP (hidden when the deposit is 0), with green + / red - change floats like the main currency and RP rows
- **Chat showcase previews can be pinned**: hovering a showcase broadcast in chat used to lose the preview as soon as new messages pushed it away; now a hover tooltip says "Click to pin on screen for Xs" — clicking keeps the preview on screen (new chat messages and moving the mouse no longer hide it), and clicking again cancels early. The pin duration is configurable in the gear settings on the market entry screen (default 5 seconds)
- **Pokédex status on the Pokémon Market, Auction House and shops**: each Pokémon icon in the lists, the buy / bid dialogs, and the RP shop / custom NPC shop (purchase / claim) grids now shows a small corner badge at the top-left — a **caught** icon if you have caught the species, a **seen** icon if you have only encountered it, and nothing if you have never encountered it. It reflects your own Pokédex (catching any form counts as caught); in shop grids that also carry the "illegal" mark, the illegal stamp sits on the left with the Pokédex badge next to it on the right

### Changes

- **The item listing dialog now shows the price above the quantity**: matching the auction screen and the usual price-first input flow (labels swapped as well)
- **The item listing dialog gained an "M" button**: one click fills in the maximum quantity of that item in your inventory (the same number as the "up to N" label), no manual typing needed

### Fixes

- **Depositing more than the wallet balance gave no feedback and cleared the amount**: an over-balance amount now plays a failure sound immediately and keeps the input; server-side deposit / withdraw rejections also play a failure sound now
- **The claim button greyed out after claiming only part of a claim shop's stock**: it now stays usable while any item can still be claimed, and greys out only when there is truly nothing left
- **The Player Overview sort-direction button always showed ↑**: switching sort direction left the icon unchanged even though sorting worked; it now shows ↑ / ↓ correctly
- **Deleting a claim shop and recreating it with the same shop ID inherited the old claim refresh countdown**: it showed "Refreshes in X" yet allowed claiming; deleting a shop now clears every player's claim period on that shop (claim records are unaffected)
- **Withdrawing more than the deposit balance was silently blocked**: it now shows "Not enough deposited" (previously only a failure sound)
- **Hovering an item auction broadcast in chat showed a too-narrow panel with truncated auction info and the currency symbol overlapping the border**: the item panel was sized only from the item's tooltip; it now also measures the auction footer (seller / current price / starting price / minimum increment / end time / leader) and widens to fit, with room reserved for the currency unit after each amount

## 1.3.4 (released)

### New Features

- **Card shopping discount**: holders of the Meowth·Volt Card / Meowth·Genesis Card get a price discount when buying from the RP shop and custom NPC shops (off by default)
  - The discount rate is set in the purple / black card config screens; the Genesis Card takes priority when both are held
  - Each custom NPC shop can override it: blank = follow the card config, 0 = no discount in that shop
  - The buy dialog shows the discount, and the purchase confirmation lists the original and discounted prices; the final price is at least 1
- **Card application ban**: a new "Card Ban" tab in Finance blocks a player from applying for a chosen card (timed or permanent, with an optional reason)
  - Blocked players cannot apply even when every condition is met: the Apply button is greyed out and shows the reason when clicked
  - Revoking a card (Cards tab or `/market card revoke`) **automatically adds** the player to this list (permanent by default, can be lifted anytime)
  - A player can have two entries, one per card
- **Card status is now readable by datapacks / commands**: card holders automatically carry the entity tags `cobblemarket_purple_card` / `cobblemarket_black_card`, and the scoreboard objectives `cm_purple` / `cm_black` hold 1 (0 without the card)
  - Server owners can use datapacks to build things like "card holders are immune to certain negative effects" or "only card holders may enter this area"
  - Synced automatically on login / card grant / card revoke — no setup needed; an example datapack is included in the docs

### Changes

- **Card config screens no longer repeat the card name**: row labels on the purple / Genesis card config screens drop the card name (the page title already says which card it is)

### Fixes

- **The custom shop search box could not find datapack-defined custom items**: matching now also uses each offer's display name
- **Searching certain terms in the Item Market could disconnect players**: short queries matched too many items and the request exceeded the packet limit — fixed
- **The Item Market / Auction House / Buy Orders could not find datapack-defined custom items**: matching now also uses each entry's actual display name
- **Polymer-style "client-disguised" items could not be listed**: the Item Market and Auction House now take the real server-side item from the inventory slot
- **Those items showed as Air / had no icon after listing**: listings now store an extra client-side copy of the item for display
- **Polymer-style "client-disguised" items had no icon in chat shares or auction notifications**: they now use the client-side copy for display
- **Long player names overflowed the bid dialog**: the seller / highest-bidder rows now widen the dialog to fit (item auctions' right column too)
- **With the player-name suggestion list or the sort list open, rows underneath still highlighted and clicking empty space could hit their buttons**: fixed in Finance, Ban Management, Permission Management and Player Overview

## 1.3.3 (released)

### Changes

- Adjusted the position of the ID card rotation button (moved to the left equipment column)

### Fixes

- **Some textures missing in the ID card's spinning mode**

## 1.3.2 (released)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### New Feature

- **The ID card model can spin in place**: a small button at the bottom-right of the player model on the market ID card toggles between **following the mouse** and **spinning in place** (the choice is remembered); the model on ID cards shared to chat **always spins**
- **Equipment and XP on the ID card**: a **4-slot equipment column** (helmet / chestplate / leggings / boots, with durability bars, same dialog-style frame as popups, empty slots framed too) is now shown to the left of the player model on the market ID card, and an **experience bar + level** (matching the vanilla HUD) is drawn centred along the bottom of the card. **ID cards shared to chat show them too** (a snapshot of the equipment and level at the moment of sharing)
- **Fine-grained feature switches**: server owners can enable or disable market features individually; the main RP Shop can also be disabled on its own (new installs enable RP with the main shop off, while existing configs keep their current state)
- **Purchase cooldowns for custom shops**: normal purchase shops can apply per-player cooldowns in hours (0 = off), in two independent layers that can be used alone or together: a **shop-wide cooldown** (after buying any slot, the whole shop is locked for that player) and a **per-item cooldown** (each item ticks separately — buying one only locks that item, the rest stay available). When both apply to the same slot, the longer one wins; a single slot can still override it in the slot editor (blank = follow the shop setting, again taking the longer one). Any slot with a cooldown is **limited to 1 unit per purchase** even with unlimited stock, and cooldowns start only after a **successful purchase** (failures, full inventory and insufficient funds do not trigger them). They use server time, survive restarts, and are cleared for a slot when it is delisted and re-listed. After creation, open **"Set cooldowns"** in the shop management screen to change both at once, and use the **Reset cooldowns** button to clear every player's cooldowns on that shop (handy for testing; asks for confirmation). Commands: `/market shop cooldown <id> <hours>` (shop-wide), `/market shop itemcooldown <id> <hours>` (per item), `/market shop cooldown <id> reset` (clear records); 0 = off
- **Edit listed offers in place**: server owners / `points.shop` holders can **right-click** an existing offer to edit all of its fields (Pokémon specs, price, stock, cooldown and more) without delisting and re-adding it; **left-click still buys** for everyone (matching the released behaviour; left-clicking an empty slot adds). This applies to the main RP Shop and custom NPC shops; claim shops have no buying, so left-click edits there. A "Remove" button stays in the editor. **While an editor is open, purchases in that shop are paused** — the buy button greys out for other players and only plays a failure sound with a "shop owner is editing" notice; it resumes when the editor closes (or the editor disconnects). The server enforces this too, so forged buy packets are rejected
- **Grid hover details in purchase shops**: hovering an offer in the main RP Shop or a custom purchase shop now shows the full Pokémon specs / item tooltip, with the complete unit price and limited stock as the last line (grid prices are abbreviated). Claim-shop hovers are unchanged (last line = claimable amount)
- **Claim shops now leave claim records**: each claim in a periodic claim shop is written to the transaction history — type "Claimed" (not a sale), price shown as "Free", visible in the full history and in the claimer's personal history, never in the admin's personal history
- **Every shop can view its own records**: purchase / claim shops get a "Sales history / Claim history" button at the top (visible only to the server owner / `points.shop` holders) listing only that shop's sales / claims. ⚠ Records created before this update carry no shop ID and will not appear here (they remain in the full history)
- **Search in custom purchase shops**: a search box at the top-left (available to all players) searches the whole shop across all pages by Pokémon / item name; results are paginated, and clearing the search restores normal pages

### Changes

- **ID cards shared to chat no longer show "Online"**
- **Removed the "credit requirement" from the black card (Genesis Card) application conditions**
- **Buy-order fees are now paid by the buyer (the order creator)**: previously the fee was deducted from the deliverer's payout (deliver 640 → receive 608). Now the max price **plus an estimated fee** is frozen when the order is published, the actual fee is charged against that escrow at the actual delivery price, and **the deliverer receives the full amount**. Any over-frozen price difference and fee difference is refunded to the buyer on delivery / close / expiry with a chat notice (amounts use the order's currency, RP orders show the RP icon). ⚠ Orders created before this update have no frozen fee and still deduct it from the deliverer

### Fixes

- **Seller avatars no longer fall back to the default skin when the player is offline**: the player avatars in the Pokemon market, auction house (both tabs), buy orders (both tabs), the Meowth Bank card-holder lists and both admin screens now **cache the real skin** and fetch it from Mojang for offline players, instead of locking onto the default Steve forever once a single lookup misses
- **Buy-order deliveries are no longer capped at 64 per delivery**: the delivery dialog used to compute the limit from a **single inventory stack** (at most one group), so even with hundreds or thousands in your inventory you could only deliver one group at a time and had to wait for the buyer to confirm before delivering again. It now uses the **total amount of that variant** in your inventory, so you can deliver a whole buy order in one go
- **Shop sales no longer count towards the lister's personal transaction history**: purchases from the main RP Shop and custom NPC shops now appear only in the full transaction history (buyers still see their own purchases). Custom-shop sales show the **shop name** in the seller column instead of "Shop"
- **Underlying lists no longer highlight rows while a dialog is open**: fixed across the Pokémon market, auction house, buy confirmation, admin lists, blacklist, price limits, permissions, loan history, buy orders, item selling, custom shop management and other screens; rows stay visible (dimmed by the overlay) but no longer react to the mouse until the dialog closes

## 1.3.1 (released)

⚠ **Client and server must be upgraded together** (this version changes network payloads).

### New Feature

- **The "Illegal" mark is now visible across the trading screens**: a Pokemon tagged Illegal in the RP shop (or by a datapack) **stays recognisable once it leaves the shop** — an "Illegal" stamp is drawn on the **top-right corner of its icon**, in **both list rows and the dialogs opened from them**: selecting a Pokemon to sell, creating an auction, pending pickup, the Pokemon market, the auction house and the admin screens for both Pokemon and auctions, plus the buy-order delivery review dialog. ⚠ It sits mirrored against the "untradeable" lock (lock top-left, stamp top-right); the two states are independent. ⚠ The check reads the **mark on the Pokemon itself**, not a snapshot taken at listing time ⇒ listings and auctions **created before the update still show it**, with no re-listing needed; a `cobblemarket:illegal` written in your own datapacks is recognised too

#### Custom NPC shops

- **Spend RP at an NPC**: server owners can create any number of custom shops and bind existing NPCs to them (Easy NPC / Impactor / vanilla villagers — **any entity**); **right-clicking that NPC opens the shop**. It uses the same background as the RP shop with the shop name as its title, and buying / delivery (party / PC / inventory / pending pickup) work exactly like the RP shop.
- **Each shop is independent**: offers, stock, prices and the open/closed state are per shop. A shop can also **sell only Pokemon, only items, or both** (`/market shop type <id> pokemon|item|both`) — a single-type shop shows **no tabs**, just the grid for that category. Offers are configured right in the shop screen (the same editor as the RP shop).
- **Each shop can choose its settlement currency**: pick **primary currency** or **RP** at creation (primary by default). Prices, charges and the insufficient-balance message all use that shop's currency, and **the RP master switch only affects RP-priced shops**. ⚠ The currency can only be changed while the shop has **no offers**, via `/market shop currency <id> primary|points` (changing it after prices are set would reinterpret every price).
- **Management commands**: `/market shop create|delete|list|rename|type|bind|unbind|enable|disable|open` — all use the `points.shop` permission (**OP alone is not enough**). `bind` / `unbind` target **the entity you are looking at**; one NPC can serve only one shop, and a shop can have several NPCs.
- **Shop management screen in the admin panel**: a **Custom Shops** button at the bottom of the admin panel, right of the market switch. Each shop is one row with the **3D avatar and name of its bound NPC**, and hovering shows the full info (ID / type / open state / offer counts / bound NPCs). Creating, renaming, changing the sale type, opening/closing, binding/unbinding, editing offers and deleting are **all done here**; binding lists the entities within 16 blocks (avatar + name + distance), so you just click one.
- **Periodic claim shops (daily / weekly / monthly — any period)**: set **Shop mode** to **Periodic claim** at creation and fill in the **claim period** in hours (24 = daily, 168 = weekly, 720 = monthly). Players press **Claim** to **collect everything at once**; the per-slot amount is **per player per period** (default 0 = not offered, **unlimited is not allowed**). The period is a **rolling cooldown** that starts when the player actually receives something; **anything that does not fit stays in the shop** (clear your inventory and claim again) but does **not stack** — whatever is left unclaimed expires at the end of the period. Claiming is free and **not affected by the RP master switch**; the period can be changed any time with `/market shop period <id> <hours>` (the mode itself is fixed at creation). **Hovering a slot shows its full details** (level / form / shiny / ability / IVs / moves / held item for Pokemon; the vanilla tooltip for items), with the claimable count on the last line.
- **Server-wide announcement for shiny Pokemon**: when a player **buys** a shiny Pokemon from a custom shop or the RP Shop, or **claims** one from a periodic-claim shop, the whole server sees `[Merchant] Congratulations to <player> on purchasing / claiming ★[<species>]!` Custom shops use the **name of the NPC the player right-clicked** (falling back to the shop name when that NPC has no custom name or the shop was opened another way); the RP Shop uses a fixed tag built from the **currency icon** (`[Ⓡ Shop]`, with no “RP” text in game). The name supports **hover for the big preview and full tooltip**.
- **Opening / closing**: after `/market shop disable <id>` the NPC no longer opens the shop and the server rejects all purchases from it; offers and settings are kept, and `enable` restores it.
- **Price limits now support RP**: each rule can use the **primary currency** or **RP** (primary by default), and **the Pokemon market, item market, auctions and buy orders are all checked against the currency of the transaction** — RP trades no longer skip price limits. The add / edit dialog gets a **currency toggle** to the right of the price box (the same control as the listing screens), and each row shows the currency icon of its rule. ⚠ Old rules load as primary currency.

### Fixes

- **RP reward rules only loaded folder-form datapacks**: a `.zip` dropped straight into `datapacks/` **now loads as well** — previously it was **silently ignored** (the log only showed `0 file(s)`, no error). The zip only needs `pack.mcmeta` at its root; folder-form datapacks keep working

## 1.3.0 (released)

### New Feature

#### RP (premium currency)

- **RP runs alongside the main currency**: when listing a Pokemon or an item, or creating an auction or a buy order, you pick which currency to price it in — the listing screens have a currency toggle next to the price box (main currency <-> RP icon), the listing fee is charged in the same currency, and RP fee rates are configured separately by the owner (free by default). RP **cannot be exchanged or transferred**, and takes no part in the finance system — card fees and discounts only ever apply to the main currency
- **Where RP comes from is entirely up to the owner**: it is simply a **premium currency** running alongside the main one and is **not tied to any particular source** — hand it out as a **quest / event reward** (via redeem codes), sell it as a **top-up currency** (see In-game top-up below), do both, or skip top-ups entirely
- **In-game top-up (optional)**: configure top-up tiers and a payment QR under Server Config -> RP Config (a personal payment QR is enough — no merchant account needed); players pick a tier, scan the code, pay, and tap "I have paid" — the owner checks their own statement and grants the RP with one click. QR and coupon images go into `config/cobblemarket/qr/` and `config/cobblemarket/icons/` (PNG only, max 512KB and 2048x2048 each); a tier can have its OWN "fixed amount" QR code or its own coupon image. Every order gets a 6-character order number (with a check digit against typos), and the player pays **exactly the tier price**; ⚠ fee-charging providers (PayPal / Stripe) reduce the amount that actually arrives, so match by **order number** there
- **Orders are visible on both sides**: the admin panel has "Top-up Orders" (badged while orders await confirmation) with **Pending / Finished** tabs, search by **player name or order number**, and a confirmation dialog before granting or voiding, while the online owner gets a chat notice the moment a player submits an order; players have "My Orders" with their full history (granted and voided included), order number, amount, **status** (awaiting payment / awaiting confirmation / granted / cancelled / expired / voided by an admin) and creation time
- **RP balance is visible**: RP shows on the line **below** the main balance (with green/red floating deltas when it changes), sharing the **same background box and the same display switch** as the main currency (both rows show and hide together); the entry screen shows a line of RP below the balance as well. Both hide when the server has RP turned off
- **The player overview supports sorting by RP balance**: the sort field list includes RP, shown with the **currency icon** instead of the text "RP"; rows and the hover card show the value with the RP icon. The field is hidden when the server has RP turned off
- **Audit and order ledgers**: every RP change is written to CSV under `config/cobblemarket/points/` — grants, reclaims, redemptions, top-up grants, and **player-to-player sales settled in RP** (market, auction and buy orders; both sides get their own row, with fees written into the details — auction and buy-order funds are taken when a bid / order is placed, so those two are recorded at settlement); top-up orders get their own ledger covering every step (created / claimed paid / granted / voided)
- **RP is always shown as an icon**: chat messages, command feedback, screen titles, buttons and tooltips all use the icon, so **the text "RP" never appears in the UI**; all of them share the balance HUD's image — swap that image and every one changes with it
- **Player-to-player RP trading switch**: a second valve on top of the RP master switch, off by default; while it is off the currency buttons in the listing and market screens are **greyed out** (clicking explains why) and the server refuses RP listings outright; with the RP master switch off those buttons are not shown at all
- **Markets are viewed one currency at a time**: the Pokemon and item markets (including both admin market screens) get a currency button to the left of Back, switching between main-currency and RP listings — prices in the two currencies are not comparable, so mixing them would break price sorting and filtering; switching returns you to page one. ⚠ **The currency follows you between these screens**: clicking Sell on the RP page opens the listing screen **already on RP**, and coming back from a listing lands you back on the RP page
- **Auctions and buy orders can take RP too**: pick the currency with the button next to the price when creating either, and the auction house, buy order list and admin screens switch the same way; fees use an **independent RP rate** (free by default), and card discounts / overdue doubling do not apply to RP. When an RP buy order is fulfilled the seller is **paid immediately** (RP never goes through the pending-balance ledger, same as RP auctions)
- **The transaction ledger carries a currency column**: the daily CSVs under `config/cobblemarket/history/` end with a Currency column (PRIMARY / POINTS), so RP entries can never be mistaken for main-currency ones; the Chinese and English README files in that folder are updated too, and the ledger of the day you upgrade is archived as a `_legacy_` backup
- **Redeem codes: how RP actually gets handed out**: a plain text code that a player pastes into the redeem box on the RP Shop screen (or `/market points redeem <code>`) and the RP lands in their balance **instantly**, leaving a redemption record. Codes can be generated in game (to hand out as quest or event rewards), or let **your own website / a code shop issue them automatically** — with **externally signed codes**, a player pays on your site and **receives a code automatically**, then redeems it in game. The website and the MC server are **fully decoupled**: no open ports, no tunnelling, and the site going down does not affect the game; the server only does one thing — verify signatures — and any platform that can compute an HMAC can sign (PHP / Node / Python / Java). Protocol, config keys and test vectors are on the website's "RP External Signed Codes" page
- **Redeem codes are managed in game, and players can review theirs**: the entry sits at the **bottom of the admin panel** (gated by the "Redeem Codes" node), so creating, browsing and voiding all happen in the UI. The list shows **only a code's prefix** (a code is money — one screenshot of a full list hands out a batch), and the **Copy button** on each row puts the full code on your clipboard; creating **10 or fewer** lists them in the dialog, **more than that is written to a file** under `config/cobblemarket/points/` with the path shown. Players can open "History" in the RP Shop screen to see **every code they have redeemed**, with time, amount and **the balance it left them with**; the last **50 entries** are kept per player
- **RP listings cannot be financed**: RP and the main currency are not of equal value (where RP comes from is up to the owner — it may be bought with real money or handed out as a reward), so the Meowth instalment entry is **hidden** for RP purchases (and the server refuses them anyway)
- **RP Shop — the owner's own store**: the middle of the RP Shop screen has **8 columns × 4 rows, 32 slots**; click any slot to list a Pokemon or an item, and players buy it with RP. Offers are **recipes, not physical stock**: the Pokemon sold is **generated from the spec on the spot**, its **Original Trainer is the buyer by default** (an operator can set a distribution name instead — see below). Stock is per slot: leave it empty for **unlimited** (the default), or type a number to limit how many are sold; prices are set by the owner and are **not subject to price limits, blacklists or fees**
- **Pokemon offers are highly configurable**: species (searchable by localized name), form, shiny (never / always / by chance), level, gender, nature, ability, ball, size, Alpha, Tera type, Gmax, Dmax level, held item, tradeable, **minimum perfect IVs** (how many stats are guaranteed to be 31), plus **four move slots** — every move the species or form can learn is selectable (not limited to what that individual already knows), **filterable by source** (level-up / TM / egg / tutor / evolution / form), so tutor and form-exclusive moves are right there; any slot left empty is filled at random on generation
- **Variant as its own field**: listing a Pokemon has a **Variant** button below Form, for **species features** on their own — Arbok's 22 face patterns, Pikachu's caps, Alcremie's creams and decorations, Spinda's five sets of spots. **Each dimension is picked independently** (choosing a pattern does not touch the cap), only the ones that species actually has models for are listed, and the preview on the right updates as you pick
- **A listed Pokemon can be given an Original Trainer (distribution style)**: an **OT input box** sits to the right of "Min IVs" — type a name (e.g. "Satoshi") and every Pokemon bought from that slot is generated with that name as its Original Trainer, exactly like an **official event distribution**, instead of the buyer. **Leave it empty and it stays the buyer**. The buy window shows which OT the Pokemon will come with, so customers see it before paying; names are capped at 16 characters
- **Item offers copy the exact item in your hand**: the hand button next to the search box captures **every component** of the held item — enchantments, damage and custom names, plus **mod-specific components** such as plugin / upgrade data — so buyers receive **exactly what the operator held**. ⚠ To sell a **brand-new** item instead, pick it from the **search box**
- **Listing a form that needs a prerequisite warns you first**: the Pokemon listing window has an **always-present red warning sign** (⚠) just left of its Add button — clicking it opens a screen about the forms that **need a condition met to transform** (Mega / Primal / Zen Mode and the like: holding a specific item, knowing a certain move, or reaching a level). ⚠ Spotting them relies on a **fixed list**, and new forms added by your own datapack or an add-on are not on it — so the entry point stays put and the call is yours; it turns **red** when the form you picked is one of those. The shop **creates the Pokemon already in that form** with the condition **never met** — the form's item pairing is broken (a Mega with no Mega Stone), a held-item slot is freed up for a second item, and add-ons treat "it already is that form" as fact, so it **cannot be undone**. ⚠ A warning only — the **server does not block it**
- **You can mark a listed Pokemon as Illegal**: the Pokemon listing window has an always-present **Illegal** toggle just left of Add (Pokemon listings only). Turn it on and **every Pokemon bought from that slot** carries the `cobblemarket:illegal` tag — the tag is **written onto the Pokemon itself** (a Cobblemon Pokemon property), so it **travels with the Pokemon**: if the buyer resells it, the tag goes with it, and any tool that reads Pokemon data can see it. Whether to turn it on is **your call; the mod never judges for you** (the form warning above is a heads-up, not a requirement): switch it on for Mega collectibles, event prizes and the like, leave it off for ordinary Pokemon. **Tagged slots show a red mark in their top-left corner, and the buy window shows it too.** ⚠ It marks whether a Pokemon is "off", **not where it came from**; it is **a different thing from the automatic shop tag** — every Pokemon bought from the RP shop automatically carries `cobblemarket:shop` ("came from the shop", **not a sign of being illegal**). Both tags are **saved with the Pokemon and cannot be removed by players**; datapack / modpack authors can write `"cobblemarket:illegal"` themselves to mark illegal Pokemon of their own — see the website for the syntax
- **Listing can unlock the ability and move pools**: the Pokemon listing window has an **unlock** toggle at the **top right, just left of Snapshots** (a padlock; it flips to an open padlock when on) — turn it on and the **ability** and **moves** you pick are no longer limited to what that species or form can have: you can pick from **every** ability and move in Cobblemon. ⚠ Turning it on **also marks the Pokemon as Illegal**; conversely, turning Illegal off switches this back off too, clearing any out-of-pool ability / move back to random
- **The Illegal tag can be removed**: `/market tag remove <player> <slot> <tag>` (**server owner only**) — strips the given tag off the Pokemon in that player's **party slot** (Illegal is currently the only removable tag). ⚠ This is the **only** way to undo it: once tagged it cannot be washed off (`/pokeedit` cannot do it, and the shop toggle only affects newly created Pokemon); ⚠ party only — for one sitting in the PC, have the player move it to their party first
- **Everything is picked while looking at the Pokemon**: form / variant / nature / ability / Tera and the rest all open as **a list on the left with the large preview on the right**, so it no longer feels like a separate screen; the Variant and Marks buttons also got hover popups for what does not fit
- **Item offers are searched right in the window**: type an item name **in the listing window itself** to find it (item ID, localized name, enchantment or move all work) and **enchantments and custom names come along**; the hand button to the left of the search box instead takes the item you are holding. A **large item preview** sits on the right — enchantments and custom names are visible at a glance
- **RP admin rights come as four nodes**: the RP management permissions are split into four nodes the owner can hand out individually — **Check Balance** (read-only, handy for support staff), **Redeem Codes** (create / void — this mints RP), **Top-up Orders** (verify payments, confirm / void orders) and **RP Shop** (list / edit / remove shop offers). ⚠ **OP means nothing for RP**: RP Shop listings, redeem-code creation and RP config read/write all check a **permission node or the server owner list** — in RP, operators and regular players are treated exactly the same. **The two commands that hand out or claw back RP are owner-only** (the server console still works, so **FTB quest rewards keep working**)
- **Shop purchases are recognisable in the history**: RP Shop sales show "[icon] Shop" (gold, the same colour as the RP Shop title) in the seller column of both the personal history and the all-transactions history, instead of the admin who listed the offer — so "bought from the owner's shop" and "bought from a player" are told apart at a glance. When it does not fit, the row truncates to "…" (hover the row for the full text). ⚠ The transaction ledger CSV gains a **Source** column (market / shop) at the end
- **The balance follows the page**: switching to the RP page in the market / auctions / buy orders also switches the balance in the top-left corner to the RP balance (icon) instead of the main currency. ⚠ **The RP page hides "pending" and the Collect button** — RP from a sale goes **straight into your balance**, there is no "money waiting to be collected", and showing it would imply otherwise
- **RP as a quest reward (optional)**: the RP config screen has a "**delegate give/take**" switch (off by default; turning it on opens a confirmation dialog with a 5-second cooldown on the confirm button). When on, **player-ops (permission level 2+)** can also grant/take RP with `/market points give|take` — so quest mods such as FTB can hand RP to a player automatically the moment they finish a quest (write `/market points give @s N` as the reward). ⚠ Turning it on accepts that any player-op can grant RP (/op is transferable); keep it off if RP is a top-up currency you hand out yourself. ⚠ The switch only affects the grant/take commands — permission grants, bad-debt cancellations and everything else still require you
- **Players earn RP by playing, with the rules written in a datapack**: describe rules like "catching this Pokemon pays N RP", "anything from this mod's namespace pays N", "legendaries / shinies / Alphas pay N". When a player triggers one, the RP arrives automatically with a brief "Reward +N" line above the hotbar (rewards within one second are merged into a single line), **with the RP gain sound at the same moment**. Five triggers are supported — catch, hatch, battle win, fossil revival and evolution (**battle wins count only wild / NPC battles; player-vs-player does not**, to stop farming) — and conditions can be freely combined from **species / mod namespace / form / variant / species labels / shiny / Alpha / hyper-trained / perfect IV count / level**, with the **first matching rule from the top winning**. Anti-farming defaults to "**pay once per species**"; you can also use a **decay** table (100 for the first, 50 for the second, …down to 0), and set a **per-player daily RP cap**; ⭐ rules can also **exclude** things ("legendaries pay 2000, but not the Corrupted / Shadow variants") — modded Pokemon often **inherit the base species' labels**, so without exclusions you could not give a variant its own reward. Battle-win rules can additionally use `"target": "opponent"` to match **the defeated opponent** ("defeat a Rayquaza"), `"battleType": "wild" / "npc"` to count only wild / only NPC battles, or `"target": "npc"` + `"npc": ["yourpack:elite_four_member"]` to judge by **the defeated NPC** once per battle regardless of its team, with `"daily_count": 5` capping payouts per player per day. ⚠ This feature is **off by default** — enable it in the RP config screen (the switch opens a confirmation dialog with a 5-second cooldown), and a modpack shipping its own reward rules does not change that; **if you sell RP for real money, enabling it hands RP out automatically, so be sure before you turn it on**. ⚠ `/market points rewards species` lists every species and `rewards labels` every available label; how to write the rules is documented on the website's "RP Reward Rules" page, which includes a ready-to-copy example datapack
- **Reward progress can be reset separately**: `/market points rewards reset all` (or `reset <player>`, offline players included; `reset event capture all|<player>` resets one event type only) clears only the times-paid counters and today's daily-cap totals — **no one's RP balance is touched**. Progress lives in its own `cobblemarket_points_rewards.dat`, so deleting that file (with the server stopped) only resets progress, too
- **The balance ranking can be exported for your own tools**: every few minutes the mod writes **every player's balance** into `cobblemarket_points/` inside the save folder (`ranking.json` is the whole-server ranking, `players/<uuid>.json` is a single player's balance), for **your own holograms / signs / website** to read — the mod itself displays nothing, how you show it is up to you. **It only writes when a balance actually changed**; the interval defaults to 5 minutes and is configurable, and `/market points update` refreshes immediately (command block on a clock). The file format is documented in `README_en_us.txt` inside that folder. Separately, `/market points top [page]` lists **every** player with a balance, highest first, 10 per page with page buttons. ⚠ **Owner-only** — server-wide balances are sensitive; to show a ranking to everyone, build one from the exported files above

#### Interface

- **List scrollbars are draggable now**: every screen with a scrollbar (RP shop option lists, transaction history, recharge orders, the Meowth Bank holder boards, all the config screens...) — those bars used to be **display only**, leaving the mouse wheel as the only way to scroll. Now you can **drag the handle** and **click an empty spot on the track to jump there** (much faster on long lists). The mouse wheel keeps working. ⚠ The bars were also **unified in looks** (1px track + 3px handle); a few screens used to draw two equal-width thin lines.

- **Blacklists and price limits can target variants**: Pokemon rules gained a **Variant** column, **multi-select** — patterns / cosmetics / caps each ticked on their own (a Pokemon can be blocked for both a classic and a dark pattern at once). Together with Form it forms **three tiers**: **All** (form and variant together; the other two buttons grey out), **Form** only, and **Variant** only — the Form list gained an **Any** entry (form takes no part in matching) so that the "variant only" tier is actually expressible. ⚠ When a blacklist or price limit blocks a trade, the message now carries **the conditions of the rule that matched**, e.g. "This Pokemon is blacklisted from trading (Form: Any · Variant: Rage Candy Bar)" — without it players assume the **whole Pokemon** is banned when only one variant may be

### Fixes

- **Lists said "nothing here" before the data had even arrived**: the auction house, buy orders, pending returns, transaction history, loan history, blacklists, price limits, bans, permissions, RP redeem codes, top-up orders, the Meowth Bank holder boards and other list screens showed their empty message the instant they opened, before the first packet came back — which reads as data loss. They now show "Loading…" until the first response, and only then the real empty state (the item market already worked this way)
- **Opening certain RP screens in single-player paused the whole world**: five screens — Top-up Orders, RP Shop, RP Config, RP top-up, and the balance HUD position editor — froze time, crops and furnaces when opened in a single-player save, just like pressing ESC. They now behave like the other screens. Only affects **single-player saves**; dedicated servers are unaffected
- **"Gigantamax" is no longer listed as a form option**: the form buttons in Blacklist / Price Limits / Buy Orders no longer offer it — Gmax is **battle-only** and players cannot normally obtain such a Pokémon, so the entry only ever produced rules that could **never match**
- **Rapid clicks no longer do "nothing at all"**: buying, bidding, listing and cancelling used to share a half-second cooldown, and clicks landing inside that window were **silently dropped** — the dialog closed, nothing was charged, and not a word was shown, which looked like a broken screen. You now get a clear "Too fast — please wait a moment" notice and a failure sound. (Background list refreshes are unaffected — those retry themselves, and a notice there would only be noise.)
- **Switching to an older build and back silently reset your config**: after running an older build once (even if you only changed some unrelated setting), coming back to the newer build **silently restored any setting that older build did not know about** — e.g. the RP Shop turned itself off, and the external redeem-code secret was wiped (**invalidating every code already issued on your website**). Saving the config now **keeps the parts the current build does not recognise**, so switching builds back and forth no longer loses anything
- **Item previews in chat: the tooltip panel was cut off and slid under the item art**: with a long name or lore the panel went **underneath the preview**, lost its left edge, and the rest of the line was trimmed to an ellipsis. Long lines now **wrap** and the panel no longer overlaps the art, so the whole panel is readable

## 1.2.2 (released)

### New Feature

- **Finance Management screen**: the entry button in Meowth Bank now opens **Finance Management** — a screen with **five tabs** (that button used to open the card management screen directly). The tabs are:
  - **Loan Ban**: type a player name (with autocomplete) plus a duration and a reason to add them to the list — listed players **cannot take loans** (⚠ deposits, withdrawals and **repayments still work**: repayments must keep working, since paying back is how a player clears their overdue status). Players are also removed from the list on this tab
  - **Cards**: the list of purple / black card holders, with a revoke button on each row (everything the old card management screen did)
  - **Credits**: look up a player and set their **borrowable limit** to whatever you want (see the next entry)
  - **Change Log**: a ledger of all of the above **plus self-service card applications** (who, when, to whom, what, and the previous value), written to its **own CSV** under `config/cobblemarket/finance/` — kept separate from the trading / loan / ban / permission ledgers, so each can be read on its own. ⚠ This ledger **starts recording with this version**; earlier card grants / revokes have no history
  - **Top Limits**: the **top 50 borrowable limits** server-wide (pulled automatically when you open the tab, or on demand via the Refresh button) — ⭐ for **discovering** players with suspiciously high limits and seeing how far ahead the #1 is (previously you could only look up names you already knew, so **players you had not thought of stayed invisible**). Each row has the same "set limit" button, so a suspicious row **can be adjusted right there**

- **The borrowable limit can now be adjusted by hand**: the limit used to be **computed from a formula only, and it never went down** (not even on overdue loans), so a server owner facing a player with an illegitimately high limit had **only a ban as a blunt instrument**. Finance Management can now lower a player's limit, or zero it.
  ⚠ **It does not pin that number down** — what gets stored is a correction applied **on top of** the formula, so afterwards **repayments and a growing trade volume still move it**. That is exactly why a zeroed limit can grow back: stopping it from growing would be the same thing as a ban.
  ⚠ **Card holders cannot be adjusted** (their limit comes from the card config and does not use the formula) — the button is greyed out for them.
  ⚠ The affected player **receives a notice** (including the reason you typed)

- **Pokémon nicknames are now shown**: hover windows, dialogs and chat broadcasts show the nickname a player gave their Pokémon

- **Pokémon icons now blink and do idle quirks**: the 3D Pokémon shown in interfaces blink at random intervals, and some species occasionally play a little idle animation (e.g. Timburr turning its log, Lucario shifting about)

- **A notice now pops up when someone else lists something**: when another player lists a Pokémon or an item on either market, or puts one up for auction, a round bubble drops down from the top of your screen (showing that Pokémon's 3D model / that item's icon) along with a short chime

- **New "Market ID Card" screen**: click the card at the bottom of the entry screen to open **your own market ID** — your 3D avatar on the left, and two columns on the right listing everything you have in this system: listings / auctions / buy orders / pending returns, balance, borrowable limit, debt, deposits and interest, lifetime trade volume, and your Pokédex seen / caught counts (**those two Pokédex lines use Cobblemon's own Pokédex icons**).
  ⚠ **The background image can be replaced with your server's own**: drop an image into `config/cobblemarket/idcard/` and enter its file name in the server config (leave it blank to use the built-in one) — the built-in image **leaves the top area empty on purpose**, for server owners to add a title or a mascot

- **Showcase to chat**: a new showcase button on the entry screen (left of Settings) opens two sub-buttons (Pokémon / Item) — pick one to post it to server chat, **hover the message for the full details**; **hold X** to quickly showcase the selected party Pokémon / the item in your main hand (rebindable). The cooldown defaults to **10 seconds** (adjustable at the bottom of the server config screen, 1–3600 seconds; shared by Pokémon / ID card / item showcases)

- **The Market ID Card can be showcased too**: a "Showcase to chat" button on your ID Card screen; the entry showcase menu now has **Pokémon / ID Card / Item**; holding **X** shows an extra ID Card box below the other two. Hovering the chat message shows the **whole card**

- **A keybind for the Market ID Card**: defaults to **I** (rebindable in Controls)

- **New "Player Overview" screen**: the admin panel gained an entry (behind the new **"Player Overview" permission node**), listing every player on the server on one line each — the right-hand cell shows the field you currently sort by, with **name search and sorting by any field** (balance / limit / debt / deposits / trade volume / Pokédex counts and more); hovering a row brings up that player's **full info card** (item by item the same as the Market ID Card). ⚠ Offline players show **the data recorded while they were last online** (marked as such on the line); online players show live values.
  ⚠ This feature **adds a network packet ⇒ both client and server must be updated** (updating only one side will fail to connect)

- **A third animation when clicking a Pokémon icon: the battle intro**: some species (e.g. Ceruledge) play a dedicated "battle intro" in the world when they enter battle, transitioning from their standing pose into their battle stance. Clicking an icon, expanding a Pokémon in chat, or holding X to showcase now picks at random (equal odds) between **the normal cry / the battle cry / the battle intro**; the celebration animation for a bought / won Pokémon picks between **the battle cry / the battle intro**. The intro is only in the pool for species that actually have one **and** whose animation carries its own cry — a click is never silent

### Changes

- **"Also block loans" moved to the Finance Management screen**: it used to be a toggle in the **ban** confirmation dialog (ticked while banning someone); it is now a **separate list** on the Finance Management screen's "Loan Ban" tab — finance belongs on the finance side, and bans only cover trading. ⚠ The ban ledger (`config/cobblemarket/bans/`) drops its "Block Loans / Prev Block Loans" columns accordingly

- **Buy order IV requirements are now "at least"**: the six IV fields when creating a buy order used to match **exactly** (entering 20 meant only an IV of exactly 20 was accepted); they are now a **lower bound** (20 or higher). The field placeholders show "≥" as well. ⚠ Existing buy orders follow the same rule — it is only more permissive, so anything that could be delivered before still can be

- **Meowth Bank: the deposit / withdraw screen now shows your current balance**: on servers with the balance HUD turned off, there was no way to tell how much cash you had available to deposit — a "Wallet balance" line now sits above the deposit balance

### Fixes

- **Buy orders: "View pending delivery" in chat opened an empty dialog**: after you rejected a delivery, that old chat notice stays — clicking it again opened a **blank confirmation dialog** (a few empty rows + Accept / Reject buttons) even though there was no pending delivery on that order anymore. It now shows "This buy order has no pending delivery right now" instead of opening an empty dialog

- **Buy orders: the quantity overlapped the remaining time in item rows**: with a longer price range, "× N" ran into the remaining time on its left. They now keep out of each other's way; when there is not enough room, the remaining time is omitted from the row (the full expiry time is still shown in the tooltip)

- **Buy orders: the currency unit stuck out of the tooltip**: the currency unit at the end of the price line (an item icon when using item currency) was drawn outside the tooltip. It is now taken into account when measuring the width

- **Pending returns: returned Pokémon showed their default form**: after a delivery was rejected and the Pokémon went back to the pending-returns screen, it was rendered in its **default form** (e.g. an Alolan form drawn as the normal one) — claiming it gave the correct Pokémon. It now uses the actual form

- **Meowth Bank: the deposit screen's daily rate hid the real precision**: after the anti-arbitrage guard clamped the rate to `0.00047619`, the deposit screen still showed `0.05%` (identical to what `0.00047` showed), so it was impossible to tell whether the configured value took effect. It now shows the actual precision (`0.047619%` / `0.047%`), up to 6 decimals with trailing zeros trimmed

## 1.2.1 (released)

⚠ **Server and client must be updated together** (this release changes the packet format).

### New Feature

- **The transaction ledger now records full Pokemon details**: the CSVs under `config/cobblemarket/history/` now also record the nickname, size, Gigantamax and Dynamax Level, Original Trainer, Tera type, moves, friendship and the held item's full data (previously only an item id). ⚠ Rows already written to the CSV before this update are not rewritten

- **Tera type shown in Pokemon info**: the type line now lists the Pokemon's Tera type (e.g. "(Tera: Electric)") — in the market, auctions, buy orders, the listing picker, pending returns and the chat hover popups; listings already up before this update show it too

- **Gigantamax / Dynamax Level shown in Pokemon info**: a new line under the type line (e.g. "Gigantamax (Dynamax Level: 5)"), in the same places as above. ⚠ When both are at their defaults the line does not appear at all

- **Original Trainer shown in Pokemon info**: a new line under the friendship line reads "Original Trainer: XX"; it still shows for Pokemon that changed hands, in the same places as above. ⚠ When there is no OT, or the name cannot be resolved, the line is not shown

- **The filter panel can now filter by Tera type and Gigantamax**: the market, auctions, the listing picker, the auction-creation picker and the admin screen each gained these two buttons in the right-hand filter panel. ⚠ Listings already on the market before this update did not record either field, so filtering by them will not list those (list the Pokemon again to have them recorded); auctions are unaffected

- **A crowded mark row can now be read in full**: a mark row collapsed into "+N" pops up a small window listing every mark when hovered (dialogs only)

- **The item market and the auction house can filter by creative category**: the filter panel gained a **Category** button that opens a grid of the creative inventory's categories; picking one shows only that category, and it combines with the search box as AND. ⚠ In the auction house it filters the item tab only; Pokemon entries are never affected

- **The auction house can be sorted**: all three tabs used to be listed "newest first"; a **Sort** button now cycles through Newest → Price ↑ → Price ↓ → Ends soon. ⚠ Sorting applies to all three tabs, and "price" means the price shown in the list

- **UI scale (affects this mod's screens only)**: the market entry screen's settings dialog gained a "UI scale" row cycling through Auto / 1-5, **default 3**, with "Auto" meaning follow vanilla exactly — on 2K / 4K displays vanilla's Auto squeezes this mod's screens, and they can now be enlarged on their own; the chat and other mods are unaffected

- **Ban management gained a "Change Log" tab**: it lists **every ban and unban** (time, operator → target, action, duration, reason), and each unban entry carries the original banner. The ledger lives in `config/cobblemarket/bans/` and is kept forever

- **A ban can now be edited directly**: every row in the ban list has an **Edit** button, so duration, reason and "Also block loans" are changed in one dialog. ⚠ Changing the duration counts from the original ban time, not from the moment you edit

### Changes

- **The force-cancel dialog now shows an item's full tooltip**: it used to show only "item name + ×count" for item auctions; it now matches the item bid dialog — enchantments, attribute modifiers, potions and custom lore all included, and expandable with Shift / Ctrl

- **The Type filter can now take two types at once**: picking a type leaves the list open so you can pick a second. ⚠ With one type selected the behaviour is exactly as before; with two, it matches only Pokemon whose types are exactly those two

- **How the UI marks a selected entry is now consistent**: lists, tabs and dropdowns use the button's own selected highlight instead of a "●" in front of the label

- **Hovering a chat announcement now shows the full details of the Pokemon or the item**: the large render sits in the centre of the screen with a backed panel of full details to its right — Pokemon and items both match their regular tooltips, and auction announcements also list the seller, current price, starting price, minimum increment, time left and who is leading. ⚠ The vanilla grey box next to the cursor is gone

- **The admin buy-order screen no longer shows a balance**: it is hidden in admin mode; the player-side buy-order screen keeps it

- **Item-backed currencies now show that item's icon inline, instead of `₽`**: inline amounts no longer read `₽` (balance HUD, market / auction / buy-order list rows, bid and purchase dialogs, loan / deposit / repayment screens). ⚠ Hover windows and chat broadcasts still spell out the item name, and virtual currencies are unchanged

- **"Reset" no longer wipes the search box**: the ↺ button in the Pokemon market's and the admin screen's filter panels now resets the filter options only and keeps your search text

- **The item market's top bar now uses the Pokemon market's layout**: Sort and Mine moved into the right-hand filter panel. ⚠ The ↺ Reset in that panel's first row only resets those three (Sort / Mine / Category), leaving your search keyword alone

- **Ban remaining time now follows your client language**: "3 天 5 小时" in Chinese, `3d 5h` in English — in the admin ban list and the chat message a banned player receives

- **The ban management screen now explains what a ban does and does not affect**: an info icon in the top-left corner shows the full scope on hover

- **Banned players are now told when they open the market**: the first time you open the market after logging in, a red message (remaining time + reason) appears in chat

- **Bans can now also block borrowing**: the admin ban confirmation dialog has a new "Also block loans" toggle (off by default). ⚠ Borrowing only — deposits, withdrawals and repayments still work

- **The borrowing entry is easier to find in English**: the Meowth Bank button (and the screen title behind it) was labelled "Meowth's Help", which gave no clue that it means borrowing — the config switch controlling it and the "unavailable" notice read the same way. They are now **Counter Loans** (the config switch is **Cash loan**), the wording already used for "counter loans" in the in-game rules and clearly distinct from "Meowth Pay" for checkout credit. ⚠ English text only; the Chinese label is unchanged

### Fixes

- **The trade history recorded the leftover stock for purchases, not the quantity bought**: listing 64 and buying 60 showed up as "4" — it now records the amount actually bought (purchase rows already written to the CSV keep the old value; delist / return / list records were correct all along)

- **The trade history did not show how many items were involved**: item records showed only the item name, so there was no way to tell how many of your listings had sold — both the row and its hover window now show "×N" (unstackable items are left alone — their count is always 1; records that predate this have no count stored, so they simply show nothing rather than "×0")

- **Some Pokémon played a swimming animation for the walk preview**: Pokémon such as Charizard and Pikachu played their water pose when hovered — they now fall back to idle (better to stand still than to play the wrong animation)

- **After a failed "Start auction" the dialog stayed open and could be clicked again and again**: price-limit failures still keep the dialog so you can fix the number and retry; every other failure closes it and returns to the auction house, with the reason still in chat

- **Rejected loan requests had no failure sound**: those refusals now play it

- **The buy dialog's input box and buttons did not follow the tooltip**: they now follow the dialog every frame, exactly like the item bid dialog

- **Buttons drifted away from the background in Meowth Bank when permissions changed while it was open**: they now move along with it

- **The item icon in the "Set up auction" dialog sat off to the right**: both modes now share one set of coordinates

- **Mark icons were drawn inconsistently on a few screens**: not centred in the bid dialog and the admin auction detail, a stray divider in the auction and admin row tooltips, a first icon row running past the divider on the buy-confirm screen, and one row of extra height in four dialogs — all four now follow the same layout

- **Ball names rendered as white text in the UI**: they now use the rarity colour, and the screens that showed no ball line at all (listing picker, auction creation picker, pending returns, admin) now show it

- **Some Pokémon had the wrong battle-cry animation** (e.g. Gurdurr could not lift its girder): fixed

- **The body froze during a battle cry, with limbs snapping back to their default pose** (e.g. Quilava): fixed

- **Pokémon listing screen: the bottom of the list wasted a full row**: it now matches the item listing screen

- **At night, icons stood up before lying down when a screen opened**: fixed, so the icon is already asleep as the screen opens

- **A Pokémon previewed right after another one performed the previous Pokémon's animation**: fixed

- **A tooltip with many lines had its top cut off screen**: it is now cut to fit the screen, with a grey "… (N more rows)" line at the end

- **Picking a Type filter left the list empty**: fixed, including the button showing an internal name such as `fire`

- **Part of the Pokemon icon was being cut off**: fixed

- **The buy dialog was too narrow and long tooltip lines spilled outside it**: it now sizes itself to the widest tooltip line

## 1.2.0 (released)

### New Feature

#### Pokemon Icon Animations (built on Cobblemon's own underlying animations; this mod only invokes and stitches them in the right places and contexts)

- **Pokemon preview switch**: a new setting to turn the hover preview off on its own (without affecting the icons themselves)
- **Keeps up with Cobblemon automatically**: when the official mod adds battle cry animations to more Pokemon, this mod **displays them without needing an update**
- **Known issue: some Pokemon play a swimming animation on hover under Cobblemon 1.8.1**: starting with the official 1.8.1, pose conditions for Pokemon evaluate differently than in 1.8.0, so some Pokemon (Charizard and Pikachu, for example) show a water-swimming motion in their icons and hover preview. It is not yet clear whether this is an intended change on Cobblemon's side, so we are not working around it for now

#### Item Animations

- **Item celebration animation**: buying an item, winning an item auction or receiving an item buy-order delivery now flies the item icon from its position in the dialog to the centre of the screen (the same entrance the Pokemon celebration uses), holds for a moment, then fades out, with a pickup sound; when no icon is available (Meowth Pay, offline delivery) it still drops in from the top with a bounce
- **Item hover preview**: hovering an item slot in the Item Market, or an item row in the Auction House / Buy Orders, shows an enlarged icon of that item on the left side of the screen
- **Separate item switches**: a new "Items" group in Settings (market purchase / auction & orders / item preview), independent from the "Pokemon" group

#### Settings Screen

- **Grouped settings**: options in the settings panel are now grouped under gold "Pokemon" / "Items" headings
- **Celebration animations are now entirely the player's choice**: the server-side master switch was removed from the Server Config; the switches in each player's settings decide everything

#### Interface

- **Custom mouse cursor**: the pointer becomes the mod's own icon while you are in the market's screens, and switches back to the system cursor when you leave; can be turned off in Settings

#### Pokemon Info Display

- **Moves shown in trading screens**: the tooltips of the Pokemon market / auction house / Buy Orders, the purchase and bid dialogs, the admin lists and dialogs, the Pokemon pickers when listing or creating an auction, and auction announcement hovers in chat now all show the Pokemon's four moves (two fixed rows, two per row, each name **coloured by its type**) — you no longer have to buy it to find out what it can do

#### Admin Permission Nodes

- **Admin duties can be delegated**: hand a single admin duty to a specific player — 9 nodes by domain (blacklist / price limits / bans / listing admin / finance / auctions / Buy Orders / market switch / trade history). ⚠ **The market switch and trade history are both their own nodes**: the former is a nuke that hits everyone, an order of magnitude away from "take down one listing"; the latter is **read-only** yet the trade log is **not public** (listings are visible to all, the ledger is not) — asking someone to watch listings should not also hand them everyone's economic history. Splitting them means anyone who wants both combined just ticks both. Delegated players now see the "Admin Panel" button on the entry screen; inside the panel, the entries they hold can be opened while the rest are greyed out with a notice on click
- **Server owner list**: the owner is the only person with all admin permissions, and the only one who can edit the server config or grant admin permissions to others. The list stores UUIDs only (renaming a player changes nothing, and nobody can claim the spot by taking that name) and **can only be edited in `serverOwners` in `config/cobblemarket.json`** (takes effect on `/market reload`). ⚠ **OP is not the owner**: any OP can pass OP on with `/op`, while only you can edit this list — so the market trusts the list, not OP. An empty list means nobody has admin access (secure default). **How to add yourself and where to find your UUID: see [Permission Nodes](https://shushenga.github.io/CobbleMarket-Website/#/en/permission) on the website**
- **Permissions screen**: a new entry at the bottom-left of the Admin Panel (server owner only) — search a player, tick the nodes, save, and it applies immediately; **hovering a node explains what granting it lets someone do** (the matching Admin Panel buttons carry the same hint), so you can see the boundary before handing it out — the node names alone don't reveal their scope; online players need no relog
- **Permission commands**: `/market perm grant|revoke|list` (owner-only; `list` shows every grant)
- **Permission change log**: the permissions screen gains a "Change Log" tab
- **Permission changes now notify the target**: when an admin node is granted or revoked the player gets a chat notice listing their full node list afterwards — no more silent changes: whoever gains a permission knows what changed, and whoever loses one knows what's gone; changes made while offline are delivered on next login

#### Sound Effects

- **Server-side event sounds**: previously only what the player started made noise (trade success/failure, buttons, card animation) while anything the server did on its own relied on chat text; now those have dedicated sounds too — **outbid**, **auto-deduct** (a loan payment taken from your balance), **overdue warning** (entering overdue / one day before a due date), **item sold** (your listing bought or your buy order delivered) and **permission change** (admin node granted or revoked) each play a sound. **Online players only**; whoever was offline gets the "offline rewards" cue when they log back in
- **Offline rewards cue**: the first time you open a market screen after logging in, a sound plays if there are Pokémon/items waiting to be claimed or unclaimed balance to collect (once per login)
- **Market open / close**: when the owner flips the market master switch, everyone online hears a sound and gets a chat broadcast ("The market is open again" / "The market is closed") instead of the market going dark silently until someone's trade gets blocked

### Changes

- **The admin panel's species and player search boxes are now one**: the admin "All Listed Pokémon" and "All Listed Items" screens each had two search fields; they are merged into a single box that searches **both the name and the seller** (the server matches either one, Chinese player names included). The placeholder text across the market screens now mentions **player** as well — it only said species / item before, so nobody knew these boxes could find people
- **Filter controls moved into a panel on the right**: in the Pokémon Market, the Auction House and the admin "All Listed Pokémon" screen the filter controls used to sit in a row above the list — opening the type / ability / nature dropdown pushed the list start down by several rows, and the dropdown itself covered the rows beneath it. They now live in a **dedicated panel to the right of the list** (toggled by the "Filter" button at the right end of the search row, collapsed by default), so the list start never moves and the four workarounds written for that overlay are gone entirely (the Pokémon tab also fits one more row per page)
- **Server Config and Permissions are now server-owner only (existing owners: read this first)**: those two entries can only be opened by the **server owner** — the accounts listed in `serverOwners`. ⚠ **The Admin Panel itself is not owner-only**: the owner, delegated admins and OPs can all open it (so they can see which features exist), and every button inside is judged by that player's own permission nodes — no node, no click. ⚠ **Add yourself before anything else** — skip this and those two entries plus every admin duty become unreachable (inside the market **the owner list is what counts, not OP**). How to add yourself: see [Permission Nodes](https://shushenga.github.io/CobbleMarket-Website/#/en/permission) on the website
- The market master switch and Server Config entries moved from the market entry screen to the bottom of the Admin Panel — the master switch is gated by the "market switch" node while Server Config is gated by ownership (delegated players and owners each operate what they are allowed to)
- Removed the Cobblemon Economy incompatibility warning: version 0.0.18 of that mod has adapted to Cobblemon 1.8 (it no longer references the renamed Pokédex field), so enabling the currency no longer logs the "will crash" warning at startup; the config comments and website docs were updated to match
- The four history lists (Trade History, All Trade History, Loan History, All Loan History) now highlight the row under the cursor and show a popup with that row's full details (time, type or status, buyer/seller, Pokemon or item name, amount) — long player names, Pokemon names and amounts that had to be truncated inside the row can now be read in full by hovering
- Trade history now shows Pokemon names in their **primary-type colour** and item names in their **rarity colour** (the same helpers the market lists use), with amounts in gold; the ledger CSV gains a "Primary Type" column (form-aware — Alolan Vulpix records Ice) to drive the colouring
- **The two finance cards were renamed**: "Meowth·Purple Gold Card" / "Meowth·Black Gold Card" are now **"Meowth·Volt Card"** / **"Meowth·Genesis Card"**
- **Both cards gained a flavour-text line** — localised for both Chinese and English

### Fixes

- **Untradeable Pokémon could still be traded through the market / auctions / buy orders**: Cobblemon lets a Pokémon be marked untradeable, but our market ignored that flag entirely — the Pokémon could still be listed, auctioned, or delivered to someone else. All three paths now block it with a message, and **the selection rows show the very same lock as vanilla**
- **"All Trade History" sent you back to the market entry screen**: it is a second-level screen opened from the **Admin Panel**, but its Back button went to the market entry — throwing you out of the admin panel entirely. It now returns to the previous level (the Admin Panel). Lists opened from the entry screen (such as Trade History) are unaffected
- **One wrong character in the config file used to wipe the whole config**: editing `config/cobblemarket.json` by hand and missing a quote (or leaving a stray comma, or using full-width quotes) made the file fail to parse — and the mod then **overwrote it with defaults**, resetting every fee, limit and finance parameter you had tuned, with **no way to get them back** and only an easily-missed note in the log. It now **leaves your file untouched** (however broken, it stays there so you can see what is wrong), saves a `.broken` copy for reference, and logs a loud error explaining the cause
- **Enchanted and renamed items rendered incorrectly in the Auction House and its Admin Panel**: enchanted books appeared as plain books and renamed items showed their default name in those views; they now render from the item's full data (both list rows and detail dialogs)
- **Held item icons ignored enchantments and custom names**: when a Pokemon's held item was enchanted or renamed, its icon in lists and detail views showed the plain item; the icons now render from the item's full data (Auction House, Buy Orders, sell-select and Admin Panels)
- **Pokemon and item names were not colour-coded**: in the blacklist and price-limit screens the names in list rows and tooltips were plain white — Pokemon names now use the **form's** primary type colour (Alolan Vulpix reads as ice, not the base species' fire) and item names use their rarity colour (matching the inventory tooltip); the species name in the buy order "View pending delivery" notice is fixed too (the whole line used to be green, tinting the name along with it)
- **Marks were missing from the auction announcement hover in chat**: every Pokemon detail panel shows marks, yet hovering an auction announcement in chat showed none — the same Pokemon read differently in the two places. Now it matches the rest (same position as elsewhere: below friendship, with anything past the first three folded into "+N")
- **The settings dialog ran off-screen (most visible with GUI scale set to Auto)**: the window behind the entry screen's Settings button stuck out past both edges, leaving even the Done button unreachable; its height is now clamped to the screen, its position is kept on-screen, and the content scrolls when it does not fit (the same approach the Server Config screen uses)
- **The "Create buy order" dialog ran off-screen (same cause: GUI scale set to Auto)**: the dialog was taller than the screen, so the top fields and the Confirm button at the bottom were cut off; its height is now clamped to the screen and the form scrolls with the wheel, with **Confirm / Cancel pinned to the bottom edge** so they are always reachable — the same approach the Server Config screen uses
- **Names in chat notices were not colour-coded**: the "your X was sold" notice was plain white — the only colourless trade notice in the mod — and now matches "listed / bought" in green; item names in bought / sold / listed / cancelled notices, auction and settlement broadcasts and buy-order messages now use their rarity colour, matching the inventory tooltip (renamed or enchanted items are coloured from their full data); Pokemon names in the outbid / unsold / force-cancelled / settled notices now carry their type colour, consistent with the server-wide broadcasts; a shiny Pokemon gets the gold star in **all** of them, buyer side and seller side, market and auction alike
- **Hovering a button under a dialog still showed that button's tooltip**: a button covered by an open dialog still popped up its tooltip when hovered; fixed for the Pokemon market, item market and admin Pokemon list dialogs

- **The Buy Order "force delist" dialog showed nothing but a name**: an admin deciding whether to force-delist an order could not see what that order actually asks for (conditions, nature/ability, IV requirements, price range, note…); it now shows exactly the same details as the row tooltip, and clamps to the screen with wheel scrolling when too tall
- **The Meowth Pay dialog gave no sign of your available credit**: you could not tell whether the instalments would fit your limit until you confirmed and the server rejected it; the dialog now shows "Available credit" centred under the title, **turned red when it falls short of the amount**
- **Icon-only buttons had no tooltip**: the "list / create auction / add" buttons with nothing but an icon (Pokémon market, item market, Auction House, blacklist, price limits) gave no hint on hover, leaving players to guess — the listing entry especially; they now all show a text tooltip. Three hand-drawn tooltips (buy-order, blacklist, price limits) that looked different from the rest were also switched to the standard one
- **Five config screens gained a scroll bar**: the finance config, the Volt / Genesis Card configs and the two card-condition screens now show that there is more to scroll
- **The hover panel jumped from side to side as the mouse moved down the list**: each row flipped it from left to right at the same height, and the next row flipped it back; the "don't cover the row button" check followed the cursor, so a dozen pixels of vertical movement inside one row reversed the decision. The panel is now simply **not drawn while the cursor sits on a row button** (that is the moment you are about to click, not read), which removes the avoidance logic entirely and with it the jumping
- **A trade history row ran past the panel edge when both the price and the buyer name were long**: the two right-hand segments were positioned by adding on to the end of the middle segment, so a long buyer name plus a large price pushed them past the panel's right border (and squeezed the middle segment down to a single "…"); the segments are now positioned from the right edge instead, with an over-long buyer name truncated (its full text is in the hover popup)
- **Pokemon names read back from the ledger showed as raw species ids**: the ledger stores a species id (such as `pikachu`) and the reader never restored the translation key, so the list displayed "pikachu"; it is restored now and the localised name shows correctly
- **The input fields on all six config screens (Server Config and its five sibling screens) were too narrow**: long values such as the auction duration tiers (`720,1440,2880,4320`) or the loan plan list showed only their first few characters, which made them easy to misread while checking or editing; the fields are now wider — long-value fields fit the whole value on screen, and plain numeric fields hold a 10-digit amount
- **The last Pokémon was never reachable at the bottom of the sell-select list**: with 41 Pokémon the list stopped at #40 (the counter read "29-40/41") and the last one could only be found through the search box. The visible-row count was computed twice with two formulas that differed by 4 pixels, which under some window sizes or GUI scales rounded to one row fewer — so it looked like "changing the GUI scale fixes it". Both now use the same formula
- **A long balance overlapped the title**: in the Auction House, Buy Orders and the auction-create screen the balance in the top-left corner grew long enough at billion scale to overlap the centred title (Buy Orders hit it sooner since its panel is narrower); it now falls back to a short form such as `12.3M` when it does not fit, and only truncates as a last resort

- **Hiding a held item made it disappear from the trading screens**: switching a held item's visibility off in Cobblemon's summary removed the whole "Held" line from the market and auction rows, their tooltips and the purchase dialogs, leaving buyers unable to tell what a Pokemon was carrying (hiding it is the player's own choice for the model — the information should not vanish with it). It is now listed as usual and marked "(hidden)"; only the Pokemon model itself goes without it

- **Installments are no longer offered when the amount is too small**: with an amount smaller than the number of periods (say 10 over 12 periods), the per-period principal divides down to 0 — the "~0 per period" figure made players think nothing would be charged, while the final period actually took the entire principal at once. Such plans are now **greyed out, with a notice when clicked**, and the server rejects them as well (blocked on both the client and the server)

- **The smartphone Market icon now reads "Open CobbleMarket" on hover** (it used to show "Pokémon" / the Chinese market label)

- **The balance HUD slid up together with the screen when closing a market screen**: with the "market animation" setting on, closing any market screen made the balance number slide up with the screen and then snap right back once the screen was gone (present since 1.1.1). The close animation now only moves the screen itself — the balance stays where it is

- **Chinese punctuation no longer leaks into English clients**: the item count line, the rule summaries in Blacklist / Price Limits / Buy Orders, and the nature line all had **hard-coded full-width** brackets and separators (`（）`, `、`) — the right typography for a Chinese UI, but on an English client they wrap English text in full-width brackets, which are also twice as wide and read as clearly out of place. Punctuation now **follows the client language**: full-width for Chinese, half-width for English

- **Player names in chat are no longer tinted by the message colour**: the auction listing and sale broadcasts are blue throughout, rejected buy-order notices are yellow, and notices and command feedback alike (cards, permissions, bans, bad-debt revocation…) go green on success and red on failure — a player name sitting inside them used to be **tinted along with everything else**, as if we had coloured it ourselves. Player names in these messages now stay **default white**, while the rest of the text keeps its colour

- **Pokemon auctions were called "items" in the notifications**: winning an auction, an auction ending unsold and an auction being force-cancelled all said "**item** sent to / returned to your pending claims" no matter what the lot actually was — a Pokemon is not an item. The same wording was on the Auction House rules page ("the winner's **item** goes to their returns"), the admin's force-cancel confirmation and the market-close confirmation (present since 1.1.1). The wording now either drops the noun or uses the neutral "**lot**"

- **The listing confirmation did not colour the species name by its type**: in "Listed X (Lv.10)…" the name took **the line's colour** instead of its own type colour — the same Pokemon read one way in the market list and another way in chat. Fixed, and shiny Pokemon get the gold star there too

- **On English clients several field hints spilled outside their boxes**: the two price fields in "Create Buy Order" (`Max unit price` measures 84px against a 74px field), its note field (`Note (extra needs, optional)` at 168px vs 148px), the blacklist add field (`Enter species name or ID` at 144px vs 132px usable) and the price-limit min/max fields (`Min price` at 54px against a field only 46px wide) — vanilla does **not** clip these hints, so the overflow was drawn straight outside the box. Chinese never showed it (「最高单价」 is 36px) — English simply runs wider than Chinese. These fields now **pick by measured width**: the full wording when it fits, a shorter one (`Max price` / `Note (optional)` / `Min` / `Max`…) only when it does not — **Chinese keeps the full wording**

- **The item market briefly said "No items." while opening, which reads as "the market is empty"**: the list is requested only once the screen opens, and until it arrives the list is still empty — "**not loaded yet**" and "**genuinely nothing there**" used to share the same message, sending players off to ask the server owner. The former now shows "**Loading…**", and "No items." appears only when there really are none

## 1.1.3 (released)

### Fixes

- **Closing a screen with Esc could make items on it briefly "vanish"**: with materials in a crafting table (or an item on your cursor), pressing Esc to close meant they didn't return to your inventory right away — they looked gone until you opened any container again (your own inventory counts). With shop mods like Shopkeepers / PlayerShops it could also leave their trade state out of sync. The cause: our "close animation" intercepted Esc and closed the screen its own way, skipping the vanilla step that tells the server "the container is closed" — so the server still believed the container was open. The close animation now only applies to this mod's own screens; everything else goes through vanilla. ⚠ Affects versions from 1.0.1 onward

## 1.1.2 (released)

### New Feature

- **Update available notice** (can be turned off in the settings on the entry screen)

### Changes

- **The repay counter shows when the next instalment is due**: the repay dialog gains a "Next period due in X days X hours" line, so you can see at a glance how long is left; overdue loans keep showing "N periods in arrears" in that same slot (the two never stack)

### Fixes

- **Loan periods actually lasted 1 day, not the documented 7**: the config comments, the in-game screens and the website all said "each period is 7 days", but the period arithmetic used 24 hours — a 12-period loan fell due in full after 12 days, nothing like the schedule players were budgeting against, and it pushed them into overdue (and the sanctions that follow) far too early (fees double at 7 days overdue / trading freezes at 14 / the loan is written off as bad debt at 30). Periods are now **a true 7 days**, matching the description. ⚠ **Loans taken out before the update**: recomputing overdue days on the new period length **cuts `6 × (periods already repaid + 1)` days** off them (a loan with nothing repaid is 6 days short of the line), so bills about to hit the 14-day freeze / 30-day write-off **can fall back inside the safe line**; the doubled fee is computed at every charge, so under 7 days it **simply stops doubling** with no action needed; freezes are re-evaluated at login / repayment against the latest overdue days — under 14 days with no bad debt **unfreezes automatically at the next login** (with a green notice), and 14+ days stays frozen. ⚠ **The "overdue" mark itself does not clear on its own** (it blocks new loans and Meowth Pay) — the player must **repay one period to catch up** or settle early to return to normal. ⚠ **Loans already written off as bad debt are not affected by this fix** (the debt is gone but borrowing stays blocked) — only the owner can handle those: `/market loan clear <player>` (or "Revoke" in the admin panel) deletes the record (debt cleared, the audit ledger keeps the trace, the money is not recovered), after which the freeze is re-evaluated and lifted; `/market unban` only lifts the market trading block and **does not revoke bad debt**. ⚠ For owners: the money behind a bad debt left the reserve pool at the moment of borrowing — an existing loss this fix does not recover

## 1.1.1 (released)

### Fixes

- **Text overflowing its control in a few screens in English mode**: with "Force Unicode Font" off, some English text drew past its button or dialog border (the Chinese UI is unaffected). Every issue found has been fixed
- **Chinese search missed Pokemon**: when one term matches several names (searching "鬼斯" — but also "鬼斯通") only one of them ever showed up; now **every name containing the text appears** (English search is unaffected)
- **Typing a Chinese Pokemon name in the blacklist / price limit / buy order screens picked the wrong Pokemon**: typing "鬼斯" actually selected "鬼斯通", so the rule silently landed on a different Pokemon. Now **an exact name match wins**, and when several match **left/right arrows** appear next to the preview to flip through them
- **Balance HUD was not hidden by F1**: it stayed on screen after the vanilla HUD was hidden (in the way when taking screenshots or recording); it now hides together with the vanilla HUD
- **Balance HUD sat on top of vanilla screens**: it covered the pause menu, options and inventory. It now **drops below those screens** (still faintly visible), while **this mod's own screens keep it on top**
- **Marks were missing from the auction announcement hover in chat**: every Pokemon detail panel shows marks, yet this one place showed none — the same Pokemon read differently in two places. It now matches the rest

## 1.1.0 (released)

### New Feature

#### Finance System (Meowth Bank)

- **Meowth Bank credit & loan system**: a new "Meowth Bank" entry on the market entry screen — credit loans repay in 3/6/12 installments (7 days each), the credit limit is computed automatically from each player's trading history, and loans pay out instantly; all loan money is accounted through a server-side reserve pool
- **Emergency loan (Meowth's Help)**: apply for a loan inside Meowth Bank — live credit limit and current debt, enter an amount, pick a plan (3/6/12 periods with configurable per-period fees), confirm and receive the money immediately
- **Repayment Counter**: a new repayment entry inside Meowth Bank — a list of outstanding loans (remaining principal / periods / overdue status at a glance) with "Pay 1 Period" or "Settle Early" (remaining principal + real-time interest in one payment)
- **Auto-deduct & overdue**: each due period is automatically deducted from the player's balance (a configurable minimum balance is kept so wallets are never emptied); insufficient funds mark the loan overdue — new borrowing is blocked with a red notice, overdue interest accrues daily, and catching up on payments restores normal status
- **Credit audit ledger**: every loan and repayment is written to standalone CSV ledgers (loan created/overdue/closed events plus per-repayment principal/interest splits, with auto/manual/early methods distinguished), in Chinese and English, split by day, for server owner auditing
- **Meowth Bank Config screen**: every finance parameter (master switch / cash loan switch / installment plans & fee rates / credit limit weights / auto-deduct minimum balance / same-IP debt cap / three overdue sanction thresholds) is edited in a dedicated Meowth Bank Config screen (entry button at the bottom of the Server Config screen)
- **Three-tier overdue sanctions**: unpaid loans escalate with overdue days — market fees double at 7 days, market trading freezes at 14 days (auto-unfreeze once repaid), and the loan is written off as bad debt at 30 days (the owner gets an alert; the player stays frozen until manually unbanned)
- **Meowth Pay (credit purchases)**: buying Pokémon/items now offers "Meowth Pay" — pick an installment plan (3/6/12 periods with per-period fees) and the server reserve pool pays the seller directly, while the buyer repays in installments; overdue or written-off players can't use it
- **Owner finance report & bad debt intervention**: the Admin Panel gains a reserve pool / total bad debt line (red alert when the pool is negative = owner debt); the all-loans ledger shows each borrower's latest IP (for spotting alts); bad debts can be revoked (a "Revoke" button in the all-loans screen or the `/market loan clear` command) — the player regains borrowing eligibility and is auto-unfrozen
- **Server-wide total volume**: the market entry screen now shows the server's all-time total trading volume right under the title (an economy-scale showcase)
- **Meowth Bank deposits (demand)**: Meowth Bank gains a "Deposit/Withdraw" entry — idle money earns daily interest (rate configurable, paid from the reserve pool) and can be withdrawn anytime (interest included); deposits fund the reserve pool for a full save-lend loop, and withdrawals stay available even when the master switch is off
- **Credit growth cooldown**: trades don't count toward the credit limit until a delay passes (default 24 hours, owner-configurable, 0 = off) — the limit grows on a delay, closing the "farm-then-borrow" window for organized quick cash-out groups; the trade-pair detection window and trade cap are also configurable (default 30 days / 3 trades)
- **Due-date reminder**: one day before each installment is due, the player gets a yellow reminder (with the principal amount), so nobody forgets a due date and slips into overdue by accident
- **Meowth Bank rules panel**: a new "Rules" button under the back button in Meowth Bank — hover it to see loan rules and consequences (installments / auto-deduct / three-tier sanctions / shared limit / interest), with key points in red
- **Bad-debt tab in the all-loans ledger**: the OP all-loans screen gains "All / Bad Debt" tabs to filter every bad debt record at once; repaid loan records are auto-purged after 90 days (the audit ledger keeps the full history forever)
- **Deposit-rate guard**: the deposit daily rate is now automatically constrained by the loan installment plans — setting it above the arbitrage-safe line clamps it back to the safe value and logs a warning, making "borrow, deposit, farm interest" impossible; lowering loan fee rates tightens the deposit rate accordingly; after saving, a yellow notice at the bottom of the config screen shows the clamped result (e.g. fee-free plans zero the rate), so the reset button never looks broken

#### Finance System · Card Credentials (Meow·Purple Gold Card / Meow·Black Gold Card)

- **Meow·Purple Gold Card**: a high-limit credential item — holders get a fixed borrowing limit set by the owner (default 1M), with a configurable server-wide card cap (default 20); the limit is bound to holder state, not the item (cards duplicated by item bugs are worthless); dropped cards vanish instantly and can be reissued at Meowth Bank (apply/reissue with a full inventory is refused with a clear-inventory hint, checked before any fee is taken); card holders are exempt from the per-IP debt cap (the anti-alt limit only applies to regular players); owners use `/market card` to give/revoke/list
- **Meow·Black Gold Card**: a credential one tier above the Purple Gold Card — limit defaults to 5M with a server cap of 5 (both configurable); applying requires already holding the Purple Gold Card (hard requirement), with the same seven configurable conditions as the Purple Gold Card; obtaining the Black Gold Card automatically removes the Purple Gold Card qualification (an upgrade replacement, no double slot); the Black Gold Card's limit and fee discount apply; the Black Gold Card icon on the right side of Meowth Bank opens the application screen; owner commands gain a card-kind argument (`/market card give <player> black`, same for revoke/list, purple by default)
- **Card management screen (OP only)**: a new "Cards" button under the Rules button in Meowth Bank (with Purple Gold Card/Black Gold Card mini icons) — lists every Purple Gold Card/Black Gold Card holder (name + held-card icons) with a per-row "Revoke" button, same effect as the command
- **Holder display panels**: a small info panel under each card in Meowth Bank (visible to everyone) — the title shows "current holders / server cap" and the panel lists the holders (name + skin avatar, row dividers, scrollable); refreshed live on give/revoke/apply
- **Purple Gold Card self-application**: owners can let players apply themselves — clicking the Purple Gold Card on the left of Meowth Bank opens the application screen, listing all seven conditions (asset / spending / credit / deposit / Pokedex seen count / Pokedex caught count / clean record) with live progress; apply once everything passes, and the fee goes to the reserve pool; enabling the switch takes a 5-second cooldown confirmation (prevents opening it before the conditions are configured); both cards' apply screens show the card's credit limit and fee discount perks
- **Purple Gold Card holder fee discount**: owners can configure a market fee discount for Purple Gold Card holders (covers listing / auction settlement / buy-order fees, stacks with overdue doubling, off by default) — holding the card makes trading cheaper
- **Purple Gold Card reissue fee**: reissuing a Purple Gold Card now costs a configurable fee (free by default), which goes to the reserve pool; the application screen shows the reissue fee for holders
- **Net-deposit card requirement**: the Purple Gold Card / Black Gold Card "deposit balance" requirement is now judged by net deposit (demand deposit − outstanding debt), so borrowed money can't inflate deposits to qualify; the application screen shows the net value
- **Card grant animation and sound**: obtaining a Meowth Purple Gold Card / Black Gold Card now plays a dedicated sound as the card flies from the application screen to the centre of the screen (one per card, the black card's is longer); the two cards have their own pacing — the purple card flies 0.7s, holds 0.6s, then fades out over 0.6s, while the black card flies 1s, holds 1.5s and fades over 0.7s — slower and more ceremonial

#### Others

- **Pokémon friendship display**: every Pokémon detail view (market hover / auction details / purchase confirm / buy-order delivery / admin lists / sell previews / pending returns) now shows friendship under the six IVs
- **Item search upgrade (follows the vanilla creative search semantics, and goes further)**: item search boxes (Item Market / admin list / blacklist / price limits / auctions / Buy Orders) now match item IDs, names, and full tooltip text; Cobblemon 1.8 technical machines (TMs) and enchanted books can be **searched down to the specific variant by move / enchantment name** (the vanilla creative search can't find TM moves — we filled in the missing move enumeration) — searching "snore" reaches the Snore TM directly in the Item Market / auctions, and yields a "TM · Snore" candidate in the blacklist / price-limit / buy-order add dialogs; enchanted books expand level by level ("Enchanted Book · Sharpness I" through "Sharpness V", entries matching that level and above — picking I bans every Sharpness book, picking the max level bans only the max level), so the resulting entry affects only that variant instead of every TM; future Cobblemon moves keep working automatically
- **Blacklist / price limits now go down to item variants**: the add dialogs gain an "Add from held item" button (a hand icon that lights up on selection, confirmed with the Add button — the dialog shows the held item's icon and name, and starting a search or picking an item exits the mode) — whatever you hold gets banned/limited, e.g. banning only Sharpness V enchanted books without touching other books; entries use containment matching ("Sharpness V" also matches "Sharpness V + Unbreaking III", so a junk enchantment can't bypass it); multiple price-limit rules apply the most specific entry first ("Sharpness V + Looting III" follows its own price range instead of being crushed by the "Sharpness V" rule); search filters down to the variant (searching "snore" only shows the Snore TM entry); batch-unban unblocks exactly what the search shows
- **Buy Orders can require item components**: publishing an item buy order can select a hand icon to carry the held item's enchantments etc. as requirements (e.g. only accepting Sharpness V books); deliveries not satisfying the component requirements are rejected, and the order list rows show the requirement
- **Item hover tooltips overhaul**: every item list and icon hover now shows the real item tooltip — TM moves in the local language, enchanted book enchantment names with roman-numeral levels, all visible in list rows and hovers; hold Shift for the full tooltip and Ctrl for component details (with instant refresh)
- **Pokémon mark display**: Pokémon detail panels (market hover / auction / auction bid dialog / force-cancel dialog / admin auction / admin Pokémon list / pending return / purchase confirm / buy-order review etc.) now show a mark section below friendship — all marks the Pokémon owns displayed between two divider lines (10 per row); marks are cosmetic and do not affect trading rules
- **Pokémon size badges**: every Pokémon list and detail view (market / auction / Buy Orders / admin / listing preview / pending return / sell select) now shows a size badge — XS/S/M/L/XL, or ALPHA for alpha Pokémon; in list rows it sits after the held-item icon; the auction chat announcement's hover shows the size as a letter after the gender
- **Custom balance HUD position**: the market entry settings gain a "Balance HUD position" row — click "Custom" to enter drag mode, hold left-click to drag the balance HUD anywhere on screen and release to place it; it snaps to screen edges and center lines and shows alignment guides; the position is stored proportionally, so changing resolution or GUI scale won't shift it; the "Show market balance HUD" label is now simply "Balance HUD"
- **Item icons show durability**: item icons in the market, auctions, Buy Orders, pending claims and the admin panel now show a durability bar (only when damaged, never at full durability); hovers add a "Durability: X / Y" line without holding Shift — no more paying full price for a nearly-broken tool

### Changes

- Card apply Pokédex thresholds: the seen count is auto-raised to the caught count when set lower (prevents self-contradictory configs)
- Selected buttons and labels de-texted
- Item names in item list rows now use rarity colors (matching the inventory tooltip)
- Auction list rows (Auction House and Admin Panel) now show abbreviated prices (e.g. 1.2k / 3.5M, consistent with the Item Market and Buy Orders; hover tooltips and bid dialogs still show full amounts with thousands separators), and the "From" prefix is dropped from the row; the seller avatar now sits at a fixed position (aligned across rows, matching the Pokémon Market) with the countdown right after it, so Pokémon names and size badges no longer get squeezed
- Pokémon names in auction list rows (Auction House and Admin Panel) now display up to 5 characters in full, truncating with an ellipsis only beyond that
- The level position in the sell-selection list is moved right (matching the auction Pokémon picker), so long names with a full set of icons no longer cover it
- Pokémon Market list rows move the seller avatar and level right and show abbreviated prices inline (hover tooltips keep full amounts), so long names with a full set of icons no longer cover them
- Auction House and admin auction rows move the avatar and countdown right so size badges no longer overlap the avatar
- Admin Pokémon list and pending-return list move the level right (matching the Pokémon Market), and admin Pokémon rows show abbreviated prices inline
- Buy order rows show longer Pokémon and item names (up to 6 CJK characters in full) instead of being cut down to three
- Auction House, admin auction, Pokémon Market, admin Pokémon list and pending-return rows move the avatar, level and countdown further right, leaving a gap after the size badge; Pokémon names in the Pokémon Market, admin list and pending returns are truncated with an ellipsis past 6 CJK characters; the inline bid count in auction rows now sits flush against the price, with a tighter gap to the bid button
- The minimum-increment hint on the auction creation screen now shows the server's configured default amount (e.g. "blank = 100") instead of a bare "blank = default"
- Project license changed from MIT to GPL-3.0 (releases up to 1.0.1 remain under MIT)
- **Cobblemon Economy compatibility warning**: Cobblemon 1.8 renamed the Pokédex field `PokedexEntryProgress.CAUGHT` to `OWNED`, but Cobblemon Economy (up to 0.0.17) still references the old name — this crashes the server whenever a player **obtains, levels up or evolves a Pokémon** (starter selection, catching, hatching, trading, levelling, evolution, form changes). Servers with this currency enabled now get a prominent warning at startup; switching to CobbleDollars / Impactor / item currency is recommended

### Fixes

- **Deposit interest lost the partial day**: interest was settled in whole days since the last deposit/withdrawal, so any partial day was discarded by the next action — depositing for 23h59m paid the same as one minute, and players who deposited daily never earned anything. Interest now accrues by actual deposit time, prorated for partial days; the meaning of the daily rate is unchanged
- **Abbreviated prices overflowing their cells**: abbreviations such as "200.0k" for 200,000 were wider than the grid/list cell when the integer part had several digits; values of 10 or more now drop the decimal ("200k"), matching the width of entries like "5.0M"
- **Meowth Bank background sat 7px higher than the market entry screen**: the background shifted up a little when entering Meowth Bank from the entry screen; one term in the anchor formula was wrong (160 instead of 146) and it now lines up exactly
- **Loan History: "Open Folder" is now an info tooltip**: on a server that button only opened the client's own folder, so it is replaced by a small icon in the top-left whose tooltip shows where the loan ledgers are stored; the All / Bad Debt tabs are now centred
- **Auction house "Mine" tab**: like the item tab, it has no filter row, so its list now starts right below the search box (it was laid out like the pokemon tab, leaving a blank row) and the divider follows suit; the "create auction" button is no longer shown on this tab
- Fixed an exploit with party Pokémon traded during battles: listing/auctioning/delivering is now blocked while in battle (previously taking a Pokémon out broke its in-battle model, and a listed Pokémon could still be switched in to fight); Pokémon bought or unlisted during a battle now go to Pending Returns instead of the party
- Fixed type names missing their type colors in the auction chat announcement's Pokémon hover details
- Fixed personal trade history being squeezed out by other players' trades: the screen now reads the last 14 days of CSV ledgers (previously only the 200 shared in-memory records), showing up to 500 entries per player
- Fixed the "Mine" button not refreshing after resetting filters in the Pokémon Market and admin Pokémon list (it could keep showing the "mine only" state after a reset)
- Fixed the buy-order delivery Pokémon icon being clipped: the idle-animation rework had overwritten its previously widened clip area back to the old values
- Fixed buy-order row icons showing the default form when the order requests a special form
- Fixed the false "market data save failed" red alert during automatic backup mods' backup runs: backup mods temporarily suspend server saving (savingDisabled), which silently skips the forced save-after-trade and tripped the mtime verification — the forced save is now deferred while saving is suspended and runs right after the backup ends, eliminating the false alarm
- Fixed missing thousands separators in price displays: the price in the admin Pokémon list hover, the admin item cancel dialog, the pending item return hover, the price-limit list and its hover, the buy-order publish freeze hint and the item market purchase total, plus every chat amount (auction broadcasts and bid warnings, card fee shortfalls, sale and refund notices, loans, price-limit warnings), now shows thousands separators
- Fixed the held-item line in the auction bid and admin auction detail dialogs missing its item icon and using a grey label (now consistent with every other screen: white label plus item icon)
- Fixed the coin sound and the failure sound playing together when bidding with insufficient funds: only the failure sound now plays, with a red on-dialog message (an invalid bid amount likewise plays only the failure sound)
- Fixed the auction chat announcement's hover details missing the colon after "Starting price" and "Min. increment", and showing the minimum increment as a plain number without gold color or currency unit
- Fixed prices missing their currency unit in the price-limit screen: range / min / max prices in list rows and hovers now show a unit (₽ for virtual currencies, the item name for item currencies)
- Fixed the search box placeholder in the Auction Hall's Item and Mine tabs not following the active tab: returning from the auction listing screen or resizing the window reverted it to "Species name..."; it now always shows the current tab's hint. Item search hints are now consistently "Search items..." across the Auction Hall, blacklist and price-limit screens
- Fixed long item names squeezing out the count in Auction Hall and admin auction rows: an over-long name truncated the "×N" suffix along with it, hiding how many are for sale — the count now always shows in full and the name truncates on its own
- **Item deduction now counts what was actually removed**: listing, auctioning or delivering to a buy order used to count the *intended* amount — if an external mod intercepted the deduction at the data layer, a listing could be recorded while the item stayed in the inventory. It now counts what was actually removed and rolls back otherwise (theoretical boundary, never observed in practice)
- **Item icons showed no durability bar**: items in lists and detail dialogs never showed a durability bar, so players could unknowingly pay full price for a nearly-broken tool or piece of gear — damaged items now show the vanilla durability bar, and the tooltip adds a "Durability: X / Y" line (no Shift needed)
- **Buyer's note hidden behind the "Select variant" button in the delivery dialog**: when a buyer left a note such as "any durability is fine", the seller could not see it in the delivery dialog (the text sat underneath the button); the content below now shifts down one row when a note is present, so the note is fully visible
- **The minimum bid increment hint on the auction listing screen never showed the server default**: the placeholder stayed at "leave blank = default" instead of showing the actual amount — the config was already fetched when the screen opened, but the field is only created when you open the listing window, so the update was always skipped (it only happened to show correctly after a window resize rebuilt the screen); it now displays correctly either way
- **Borrowing was still allowed while the market was closed**: the market master switch (emergency stop) only blocked trading / auctions / buy orders — the finance side was not gated, so players could still take out a loan from Meowth Bank while the market was stopped (not an OP privilege: everyone could). Loans are now refused while the market is closed and the "Emergency Loan" button inside Meowth Bank is greyed out; **deposits, withdrawals, repayments and card applications are unaffected** (none of them moves money out of the reserve pool)
- **Gating while the market was closed was incomplete on the client**: with the market stopped, the Pokémon / Items / Auction / Buy Orders entries still looked clickable and only told you the market was closed after you clicked, while Settings (all client-side visual toggles) and History (a read-only ledger) were blocked along with them; and Meowth Bank's "Meowth's Help" was greyed out yet still opened the loan screen, so players filled in the whole form and were only refused by the server at the end. The four trading entries are now greyed out (still clickable — you get a sound and a "market closed" notice), Settings and History stay available while the market is closed, and the greyed-out "Meowth's Help" now only shows the notice instead of opening the screen
- **Saving, adding or deleting in the admin screens gave no feedback at all**: saving the server config or permissions, adding or removing blacklist and price-limit entries, revoking a card or a bad debt — these buttons used to be completely silent (just a faint button click), so you could not tell whether the action had gone through. The server now plays a result sound for whoever performed the action: one for success, and one for a rejection (species not resolved, invalid price, the player is not a card holder, and so on) instead of red chat text alone; these results match the volume of the trade success / failure sounds

## 1.0.1 (released)

### Changes

- **Cobblemon 1.8 adaptation, 1.7 no longer supported**: this version and all future versions require Cobblemon 1.8+. Reason: 1.8's GUI Pokémon renderer (drawProfilePokemon) had a breaking signature change (boolean → ProfileTransformType + a new parameter); 1.7.x players should keep using 1.0.0

## 1.0.0 (released)

### New Feature

- New "Claim overflow" toggle in Settings (off by default): when enabled, claiming item returns drops anything that doesn't fit into your inventory onto the ground (they may despawn or be picked up by others — at your own risk); when off, the remainder stays in pending returns for next time
- **Admin "All Buy Orders" screen**: new entry in the Admin Panel to view every buy order and force-cancel them — the buyer's frozen money is refunded, pending deliveries return to their sellers, and both sides get notified (queued for offline players); Admin Panel buttons rearranged into a two-column layout
- **Cobblemon Economy currency support**: a new currency mode on Fabric (four in total now: Cobblemon Economy / CobbleDollars / Impactor / items) — servers with Cobblemon Economy installed use its currency API directly (its built-in bridge routes to CobbleDollars/Impactor backends; set main_currency to share one balance between the market and CobbleDollars merchants; Impactor can also be used standalone without Cobblemon Economy). Currency priority: Cobblemon Economy → CobbleDollars → Impactor → items; auto-detected on fresh installs, no behavior change on config upgrades; new `currency.cobblemonEconomy` switch plus optional `currency.cobecoCurrency` (POKE default / PCO) to settle in PokeDollars or PokeCoins; prices now use ₽ as the unified unit in PokeDollars/CobbleDollars modes (inline and dialogs alike)
- **Native NeoForge support**: a NeoForge build (cobblemarket-neoforge-1.0.0.jar) with feature parity and save compatibility with the Fabric build; requires Kotlin for Forge and Cobblemon (NeoForge), no Architectury API needed; Cobblemon Economy has no NeoForge build, so that platform falls back to CobbleDollars / Impactor / item currency (three in total)
- **Container content validation**: the item blacklist, price limits, and the egg-trading switch now apply to items inside containers too — listings, auctions, and buy order deliveries recursively inspect container contents (vanilla containers like shulker boxes; mod containers are not checked) so restricted items can't be smuggled past governance
- **Item variant selection for buy order delivery**: when your inventory has the same item in multiple component variants (e.g. shulker boxes with different contents), you can now pick which variant to deliver — the selection list shows icons and counts with full tooltips, and the delivery dialog has a change button; single-variant delivery is unchanged
- **Professor Oak & tip bubble**: a Professor Oak portrait now stands permanently at the market entry screen, with a speech bubble above his head showing random Pokémon trivia (498 built-in tips in Chinese and English, editable and replaceable); a new random tip is picked each time the entry screen opens, and clicking Oak switches to the next one
- **Config hot reload**: new `/market reload` command (OP) — fees, limits, durations, and toggles take effect immediately after editing the config file, no restart needed; changes to the market master switch are broadcast to everyone; currency settings still require a restart (reload notifies you if they were changed)
- **In-game Server Config editor**: a new "Server Config" button (OP only) sits left of the market master switch on the entry screen — fees, limits, durations, and toggles (15 settings) can now be edited in-game (number fields save when you click elsewhere, toggles apply instantly), no config file editing needed; currency settings and auction duration options still require editing the config file
- **Direct Impactor integration**: use Impactor currency without Cobblemon Economy — new `currency.impactor` switch (works on both loaders; NeoForge owners now have a direct virtual-currency path), the market reads/writes Impactor's EconomyService API directly; priority is Cobblemon Economy → CobbleDollars → Impactor → items; Impactor is not auto-detected on fresh installs (it is often installed as a library by other mods — auto-enabling would silently switch the currency), owners opt in explicitly; config comments now note cobblemonEconomy is Fabric-only
- **In-game balance HUD**: a market balance display in the top-left corner of the game (gold amount + dark rounded background frame, visible on every screen — players can see their remaining balance even inside bid/purchase dialogs); item currency mode counts the inventory locally in real time (dropping/picking up currency items updates instantly); virtual currencies refresh after trades plus a 30-second low-frequency fallback; three-state Settings toggle — always show (default) / show 5 seconds on balance change / off
- **Server-wide auction broadcasts**: creating or selling an auction now broadcasts to everyone in chat — hovering the lot name shows full details (Pokémon level/IVs/EVs/nature/ball, item enchantments), and clicking it jumps straight to that lot's bid dialog
- **Buy order review shortcut**: new-delivery notifications now carry a "Review" button that jumps straight to the review dialog; offline queued notices work the same way
- **Pokémon icon animation**: icons on every screen now play Cobblemon's built-in idle animation by default, with a new two-state setting to switch back to fully static
- **Enchantment details visible**: items in auctions and buy order deliveries now show their full enchantments and other tooltip lines — list hover, bid dialog, broadcast hover, and review dialog all match
- **Ledger covers auctions and Buy Orders**: auctions (listed/sold/unsold/force-cancelled) and Buy Orders (placed/filled/closed/expired/force-cancelled) are all written to the transaction history CSV, with a new enchantment summary in the Details column for exact recreation

### Changes

- The egg trading toggle moved from the Admin Panel to the new "Server Config" screen — entry button next to the market master switch on the entry screen (OP only); changes apply when you click Save, and enabling egg trading still shows the confirmation dialog (3-second cooldown); the Admin Panel's back button is now centered
- Bidding below the current price + min increment now shows a red hint under the button and plays a fail sound (previously silent, and the coin sound played by mistake)
- Quantity input limit raised from 3 to 4 digits: item sell count, item buy count, and auction item count now accept up to 9999
- New entries in the ban, blacklist, and price limit screens appear at the top (newest first) for easier management
- Auction House and buy order lists also show the newest first (live new listings insert at the top)
- Entry screen and Admin Panel backgrounds redrawn and displayed larger, several textures upgraded, no jump when switching between them; button layout unchanged
- Entry screen layout tweaks: title bolded and moved up, row spacing tightened, divider line and market-closed banner repositioned
- Admin Panel title aligned with the entry screen (gold + bold), button layout improved, back button centered when Cobbreeding is not installed
- Pagination layout revamp (pokemon/Item Markets, admin lists): a symmetric divider line added below the list, prev/next buttons no longer cover the bottom border
- Fixed the last background slice covering the rounded corners of the bottom border in all 15 three-part screens
- Buy order and auction panel textures consolidated and upgraded: shared textures, duplicates removed
- Buy order entry button icon sharpened to match the market master switch
- Divider line added between the button row and the record list in the transaction history screen (both personal and all-history views)
- Transaction history CSVs gain a "Details" column: full Pokémon stats (level/shiny/IVs/hyper training/nature/ability/gender/ball/held item/form) and item NBT as text, so compensation can recreate items faithfully from the ledger
- Price units and currency names are now unified across all modes: virtual currencies (Cobblemon Economy POKE/PCO, CobbleDollars) show only ₽ everywhere — inline, dialogs, hovers, and chat messages no longer display names like PCo/PokeDollars/PokeCoins; item currency still shows the item name
- Added a ball-type text label to hover panels and confirmation dialogs (addon balls are recognizable at a glance)

### Fixes

- **Item icons and some Pokémon model icons pierced through dialog masks**: present in existing screens (market/auction/admin) since beta.1; item icons are now hidden while dialogs are open (render-layer limit), and Pokémon 3D icons are dimmed via color parameters
- **New item blacklist entries still appeared at the bottom of the list** (the send path was missing the reverse); re-adding the same entry in blacklist/ban/price limit now moves it to the top instead of keeping its old position
- **Buy order creation dialog validation messages were darkened by the dialog overlay** (now rendered above the overlay)
- **Int overflow in fee calculation (auction settlement, seller notification, pokemon listing)**: price × feePercent could wrap around above ~214.7M, producing a negative or zero fee (fee evasion, phantom seller credit, or data corruption in the extreme case) — now computed in Long
- **Sustained FPS drops while market screens are open**: they stay smooth no matter how many listings there are
- **Garbled seller notification after a buy order delivery was accepted**: the message template has 5 placeholders but only 4 args were passed, with the amount/currency order swapped (mixed-up amounts and leftover %s)
- **First row's 3D icon in the Pokémon picker always showed the first party Pokémon after searching** (buy order delivery and auction creation — same root cause): the filtered-position index was used to look up the icon cache built with original list indices; filtering now keeps the original index
- **False "CobbleMarket state save failed" error when players log out**: on NeoForge, persistent state writes are asynchronous, so verifying right after saving misreported failures; verification is now delayed, and saves are skipped entirely when there is nothing unsaved
- **Purchase success messages showed amounts in green instead of the standard gold**: the %d placeholders dropped the text color; they now use %s with gold-formatted amount text
- **Rapid page-turning in market screens permanently grayed out the prev/next buttons and left stale content**: paging now merges clicks into a target page — each click updates the page number immediately (instant feedback), requests queue behind the server-side throttle window (pokemon market 250ms, Item Market/Pending Claims 500ms), and rapid clicks only send one request for the final page; a 1-second response timeout also force-resets the in-flight flag, so a silently dropped request can no longer lock the paging buttons (pokemon/Item Markets and both Pending Claims screens; the two admin screens also got the timeout fallback)
- **Custom Poké Balls from addon mods showed no icon or name** (previously blank due to hard-coded Cobblemon namespace)
- **Seller notification for admin force-cancellations**: Pokémon/Item Market listings force-cancelled by an admin now notify the seller with a dedicated red message (consistent with auctions and Buy Orders)

## 1.0.0-beta.6 (released)

### New Feature: Buy Orders

- Players can publish Buy Orders: a Pokémon (always 1) or items (any count) with a unit price range, visible to everyone
- Pokémon orders support: species (blank = any Pokémon), shiny (3 states), hyper training (3 states), exact IV requirements for all 6 stats, form, ability, and nature
- Fund model: publishing freezes "max unit price × quantity"; fills settle at the actual price with the difference refunded; closing or expiry auto-refunds the remaining frozen money
- **Buyer confirmation**: deliveries first enter a "pending" state (goods held in escrow, no funds moved, persisted in NBT across restarts); the buyer reviews the full item details and accepts (settles the trade) or rejects (goods return to the seller, order stays open); rejection supports an optional reason shown to the seller: "Your delivery of X to Y was returned. Note: ..."
- New deliveries are locked while one is pending (prevents overselling); if the buyer never responds, goods return automatically when the order expires
- Multiple sellers can partially fill an item order (per-item settlement); the order closes automatically once fully filled
- Seller delivery: Pokémon via the sell-selection screen in delivery mode with live match/mismatch pre-check; items via direct count and price input; server re-validates (ban/blacklist/egg switch/price limits — Pokémon matched by the delivered Pokémon's form/V-count/shiny/HT dimensions, items by unit price) before submitting
- Buy Orders support an optional buyer note (extra requirements); shown in a divider block in the hover panel and in the delivery dialog
- Delivered goods go to the buyer's pending returns and fills are recorded in transaction history; separate fee config `buyOrderFeePercent` (default 5%), order expiry `buyOrderExpiryDays` (default 3 days), and a per-player cap on concurrent orders `maxBuyOrdersPerPlayer` (default 5, 0=unlimited; Pokémon and items combined)
- The "My Orders" tab lets buyers close their orders anytime, refunding frozen money immediately
- Buy-order list search (species/item/buyer name, instant local filtering)

### New Feature: Offline Notifications

- Trade notifications while offline (listing sold, outbid, auction settled/unsold, buy-order delivered/accepted/rejected/expired, etc.) are queued and delivered on login, rendered in the player's language; up to 10 kept per player

### New Feature: Filter Rework for Market / Auction / Sell-Selection Screens

- Pokémon Market, Auction House, and sell-selection (incl. delivery mode): type filter changed from cycling to an expandable list (type names colored by their type color), new ability and nature expandable filters (abilities appear once a species is resolved from the search box; nature matches the effective nature, mints included)
- Gender filter is now a male/female icon button (♂♀ both = any, cycling to male-only / female-only); the listing selector (including delivery mode) gains the same button

### New Feature: Trading Experience Enhancements

- Nature mint compatibility: minted Pokémon show "italic base nature (effective nature Mint)", e.g. *Timid* (Bold Mint); unminted show normally; nature filters and buy-order matching use the effective nature
- Gender icons (♂ blue / ♀ red, baseline-aligned) added to the name line of every screen showing Pokémon details (market/auction/admin/returns/confirm dialogs)
- Pokémon acquisition celebration: **buying a Pokémon, winning an auction, or accepting a buy order delivery** plays a bouncing-ball animation of that Pokémon on the receiver's screen (synced with the gavel bell for auctions), visible over any screen; multiple Pokémon obtained in one batch play one after another; **two layers of switches**: server owners can disable it globally via the `celebrationAnimationEnabled` config (on by default), and players get per-scenario toggles under the **Settings** button at the bottom-right of the market entry screen — one for **market purchases** and one for **auctions / Buy Orders**
- The ban screen's player name input now suggests names from every player who ever logged into this save (including offline, from usercache) — type a prefix and pick, no more mistyped names
- **Market master switch**: server owners can shut down the whole market in an emergency (exploit, maintenance) via the bottom-center switch button on the entry screen (OP only, dual-state icon, same size as the buy-order/settings buttons) or in-game `/market off` (`/market on` to restore), config `marketEnabled` (on by default); **the button asks for confirmation before shutting down** (3-second cooldown with red/white warning lines, while restoring takes effect immediately with no dialog); while closed, all buy/sell/auction/buy-order operations are blocked with a "market closed" notice, and players' entry screens update in real time (state sent on join and broadcast on toggle) with a red banner; **players cannot enter the market screens while it is closed, so Pending Claims, balance collection, and cancelling listings must wait until the market reopens** (assets are never lost and everything is intact after reopening); **OPs keep management access** (Admin Panel stays available during closure for force-removal, blacklist and price-limit cleanup)

### Changes

- Config files self-update: new keys missing from old configs are filled in with defaults on load, so server owners no longer need to delete the config when upgrading
- Auction duration buttons on the create-auction screen now read the server's actual configuration: server owners can set any number of duration options with any values, and what players see always matches what actually settles
- Icon buttons at the bottom of the entry screen: **Buy Orders at the bottom-left** (opens the buy-order screen), **settings at the bottom-right** (opens the settings dialog, currently holding the two celebration animation toggles — market purchases and auctions / Buy Orders; future client-side personal settings all go here), and the **market master switch** bottom-center (OP only, dual-state icon); a divider line sits above the three small buttons, and rows 1/2 are tightened to give the bottom row breathing room
- Unified dialog look: the list below stays visible and dimmed under the dialog mask (Pokémon 3D icons dimmed in sync), with an opaque backing behind dialog backgrounds for a clean dialog area
- Price display polish: buy-order price ranges use k/M/B abbreviations above 10,000 (full value in hover panel); balances and pending balances use B once they reach 1 billion (full value below)
- Unified currency units: popups and hover panels now always show the currency name with prices (PokeDollars in CobbleDollars mode, the localized item name in item mode) in the same blue as the inline diamond symbol; inline rows keep the ◆ symbol to save space
- All type-colored Pokémon names across screens now render with a shadow (dark type colors stay readable on gray row backgrounds)
- Pokémon Market page button spacing optimized to match the admin listing screen, showing one extra list row at some window heights

### Fixes

- **Trade data loss when the server shuts down abnormally (killed process / crash)**: listed Pokémon or items could vanish — market data is now force-saved within seconds after every trade and immediately when a player disconnects, no longer relying on the autosave cycle; online OPs get a red-text alert if a save ever fails

## 1.0.0-beta.5 (released)

### New Feature: Cobblemon Utility+ Support (Hyper Training)

- Hyper-trained IVs now display correctly: market, Auction House, listing and pending-claim screens show "real value (trained value)", e.g. 12（31） — the same format as the party details screen
- New hyper-training filter (3-state cycle: Any / No HT / HT Only): available on the Pokémon market, the admin all-listings page, the Auction House Pokémon tab and both listing screens
- IV checks now match effective values: trained-to-31 and natural 31 are equivalent (search filters, price-limit V counts and blacklist IV matching all use effective values)
- Pokémon blacklist and price limit rules gain a "hyper training" dimension: a rule can be "No HT" (applies only to untrained Pokémon, preventing trained 6V Pokémon from bypassing rules based on real IVs); existing rules load as "Any" (unchanged behavior); both screens get a 2-state list filter and tooltip display

### Changes

- Merged the Pokémon and item blacklists into a single "Blacklist" screen: Pokémon/Items tabs (same layout as Price Limits); the two entry buttons in the Admin Panel are now one
- Pokémon blacklist rules can now be edited: a new "Edit" button per row opens a dialog pre-filled with all fields (species / IVs / form / shiny / hyper training), and saving replaces the rule
- Pokémon price limits now support forms: a rule can target all forms / the default form / specific forms, and both listing and auction starting-price checks match by form; rows and tooltips show the form
- Auction House tabs reordered to Mine / Pokémon / Items, with the Rules button joining the tab row (centered as a group)

### Fixes

- **"Unban All" button in the item blacklist dialog**: it stayed clickable while the dialog was open, and its visibility did not refresh when blacklist data arrived
- **Long Pokémon blacklist rows overlapped the remove button**: they are now truncated with an ellipsis (full details remain in the hover tooltip)
- **Old price limit entry left behind after editing**: changing the Pokémon (species / V count / shiny / form) or item and saving now replaces the old entry correctly
- **Pokémon holding a blacklisted item could bypass the item blacklist**: they can no longer be listed on the market or Auction House; held-item price limits now merge into the total price: lower bounds add up, upper bounds add up only when both sides are set

## 1.0.0-beta.4 (released)

### New Feature: Auction House

- **Auction House**: Pokémon / Items / Mine tabs, real-time countdown (seconds shown in the last 3 minutes), seller avatars, full row info (ball / colored species name / shiny star / gender / held item)
- **Create auction**: Pokémon (search / IV / shiny / type filters, same as regular listing) + Items (inventory scan) dual tabs; starting price validated against price limits (items scaled by unit price × quantity); min increment can be blank (server default); duration options; max 3 concurrent auctions per player (Pokémon + items combined, configurable)
- **Bidding**: bids charged instantly; outbid amounts auto-returned to pending balance (yellow notice); raising your own bid only tops up the difference; cannot bid on your own auction; min increment enforced
- **Anti-snipe**: bids within the last 120 seconds (configurable) reset the end time; bids after the end are always rejected
- **Settlement**: settles automatically on expiry (no need to open the Auction House — the server checks every second); winner's item goes to Pending Claims, seller receives final price minus fee (configurable 0~100%); no bids = returned to the seller; finished auction records are cleaned up automatically; seller and winner get chat notifications
- **Auction sounds**: coin sound on bid confirm; three crescendo gavel knocks at 10s / 6s / 3s (with hammer icon animation in the row); final gavel + bell on settlement. Sounds are sent only to the seller and bidders — bystanders are not disturbed
- **Rules button**: hover tooltip in the Auction House with full rules (gold headers / white text / red highlights / dividers, bilingual)
- **OP force-cancel**: new "Auctions" page in the Admin Panel (search / full row info / tooltips / two-column confirm dialog matching the Auction House) — click any auction to force-cancel it (item returns to the seller's Pending Claims, the current bidder is fully refunded, removed across the server)

### New Feature: Egg Trading (Cobbreeding Compatibility)

— Pokémon eggs can be listed on the market and Auction House: they previously failed to list because the ever-changing hatch timer data (timer/second components) never matched between the listing and the inventory item — now supported; different eggs are strictly distinguished, no mix-ups

- Eggs in listings never hatch, and buyers receive them with the same hatch progress shown at listing time
- The listing screen shows the live hatch time (consistent with the inventory screen) and removes hatched entries automatically
- Egg trading switch: off by default; toggle in the Admin Panel, enabling requires a second confirmation (3-second cooldown + red risk warnings: eggs bypass the Pokémon blacklist, and with encryption off they can be pre-filtered before hatching); listing, buying and bidding on eggs are all rejected while disabled (takes effect immediately, including existing listings)
- Blacklist integration: the blacklist takes priority over the switch (fine-grained per-variant bans), with batch ban/unban support; blacklisted eggs in existing listings can no longer be traded

### Changes

- Unified price display across all screens: `amount ◆` in currency blue (rows / tooltips / dialogs / history / Pending Claims)
- Global balance display: entry / market / Item Market / Auction House / create auction screens show live balance (auto-refreshed after trades); pending balance stays green
- "Expired Returns" renamed to "Pending Claims"; row info and tooltips aligned with the Pokémon market (ball / gender / held item / type color)
- Item Market now shows remaining stock when a purchase exceeds available quantity (concurrent buying)
- Auction sales recorded in transaction history (in-game history + local Chinese/English CSV), species names properly localized
- Adjusted row / tooltip hover and selected state colors (row_background.png texture)
- Unified "Pokemon" to the official "Pokémon" spelling in English texts (UI and config comments)
- Added icons to entry panel buttons (Pokémon Market / Item Market / History / OP Only), matching the Auction House button style
- Admin Panel: added the "Auctions" entry
- Item blacklist supports batch ban (one-click add all search matches, e.g. every egg variant)
- Config comments improved: max auction limit notes "Pokémon + items combined" and performance advice for crowded servers
- Market price input limit relaxed to 9 digits (consistent with auction and price limit fields)
- Item Market and admin "all listed items" page capacity raised from 30 to 84 items: bigger windows show more per page with less paging (smaller windows show fewer)
- Hover panels and confirm dialogs now show a "Ball:" text line (custom balls are recognizable at a glance)

### Fixes

- **Pending Claims screen showed raw translation keys instead of localized species names** (also affected regular listing returns)
- **English-mode text overflow**: shortened the claims button label
- **Currency names followed the server's language instead of the player's**: UI and chat now use each player's own language
- **Buying/cancelling could mis-deduct identical items from armor or offhand** (rare case): only the main inventory is touched now
- **Expired listings lingered for over ten seconds** (and could still be bought): they are now taken down immediately
- **Stale remove/edit buttons left after searching in blacklist and price limit screens** (only cleared after clicking or scrolling): row buttons now rebuild immediately as the search text changes
- **Searching by name in the Item Market and admin screens only filtered the current page** (targets on other pages couldn't be found without paging manually): search is now server-side global filtering, matching the Pokémon market — results appear on the first page immediately

## 1.0.0-beta.3 (released)

### New Feature

- **Price limits**: a new "Price Limits" entry on the Admin Panel, managed with Pokémon / item tabs — Pokémon rules cover four dimensions (species, blank = all Pokémon; IV count, any or exactly 0~6 perfect IVs; shiny filter, any / shiny only / non-shiny only; min / max price, either side optional); item rules are item + min / max price. When several rules match, the strictest intersection applies and over-limit prices are rejected at listing time (existing listings and purchases are unaffected); rules can be added, edited (adding the same combination overwrites it) and deleted; the data persists and is included in the save backup chain
- **Shiny filter for the Pokémon blacklist**: blacklist entries gain a shiny filter (any / shiny only / non-shiny only), enforced at both listing and purchase time; existing data is treated as "any"

### Changes

- Shiny markers unified across the mod: gold ★ = shiny, white ☆ = non-shiny / off. The filter buttons in the market, sell-select, admin listings, price limits and blacklist screens are now symbols only (labels removed)
- In-row shiny markers changed from white ☆ to gold ★ (market / admin / sell-select / returned-Pokémon rows, tooltips, confirmation dialog info lines, market icon badges)
- Row icons and the add-dialog preview model on the price limit and blacklist screens now render with shiny colours when the rule is "shiny only"
- Language files cleaned up: removed a duplicate shiny-button key and the unused `sell.shiny`

## 1.0.0-beta.2 (released)

### Fixes

- **IV filter input debounce**: typing "31" quickly could leave the list stuck on the results for IV 3; requests are now debounced and sent once typing stops
- **Ban messages follow the client language**: on an English server, Chinese players used to see English ban notices
- **Pagination button position**: the pagination buttons on all listed-item screens no longer press against the panel border
