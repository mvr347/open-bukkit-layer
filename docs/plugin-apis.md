# Functions and events between plugins

[Open Bukkit Layer](../README.md) › Functions and events between plugins

Your Paper plugin can offer functions to other plugins and call theirs. On a
[Soulshale](https://github.com/hthoene/soulshale) server it does not matter how the other plugin is built:
Java, native (Rust, C) or WebAssembly. On Paper the same jar runs too, it just finds nothing there.

```mermaid
flowchart LR
    menu["Your Paper plugin"] -- "price: diamond?" --> server["Server"]
    server -- "asks" --> shop["Native plugin shop"]
    shop -- "12.5" --> server
    server -- "12.5" --> menu
```

- **You write plugins:** [Set it up](#set-it-up), [A complete first plugin](#a-complete-first-plugin),
  [Offer a function](#offer-a-function),
  [Open or restricted?](#open-or-restricted), [Call a function](#call-a-function), [Events](#events),
  [Functions for AI agents](#functions-for-ai-agents),
  [Ask protection plugins](#ask-protection-plugins), [What you can send](#what-you-can-send)
- **You run a server:** [For server owners](https://github.com/hthoene/soulshale/blob/dev/docs/plugins-calls.md#for-server-owners)

Your other Java plugins do not notice any of this: Bukkit's services, events and plugin list stay as they
are.

## Set it up

1. Get `openbukkit-plugin-apis-<version>.jar` from the layer's
   [GitHub releases](https://github.com/hthoene/open-bukkit-layer/releases), or build it with `scripts/build.sh` (it is in `build/dist/`
   then). It is small, needs Java 21 or newer and is under the Apache License 2.0, so it fits into every plugin.
2. Put it **into your plugin's jar**. The project below does it with Gradle.

### A complete first plugin

You need a JDK 25, because the Paper API 26.4 is made for Java 25, and [Gradle](https://gradle.org) 9. The
project has three files, and the library in `libs/`:

```text
shop/
├── build.gradle.kts
├── libs/openbukkit-plugin-apis-0.1.60.jar
└── src/main/
    ├── java/com/example/shop/ShopPlugin.java
    └── resources/plugin.yml
```

`build.gradle.kts`

```kotlin
plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

version = "1.0.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.4.1.build.88-beta")
    implementation(files("libs/openbukkit-plugin-apis-0.1.60.jar"))
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}
```

`src/main/resources/plugin.yml`

```yaml
name: Shop
version: 1.0.0
main: com.example.shop.ShopPlugin
api-version: '26.4'
```

`src/main/java/com/example/shop/ShopPlugin.java`

```java
package com.example.shop;

import java.util.Map;
import org.bukkit.plugin.java.JavaPlugin;
import org.openbukkit.apis.Data;
import org.openbukkit.apis.PluginApis;

public final class ShopPlugin extends JavaPlugin {
    private final Map<String, Double> prices = Map.of("diamond", 12.5, "dirt", 0.1);

    @Override
    public void onEnable() {
        boolean offered = PluginApis.of(this).offer("shop", 1, 0)
                .open("price", call -> new Data().with("price", prices.get(call.request().text("item"))))
                .register();
        getLogger().info(offered ? "Other plugins can ask for prices." : "This server does not connect plugins.");
    }
}
```

Run `gradle build`. Your plugin is `build/libs/shop-1.0.0-all.jar`. Take the one with `-all`: the other jar
does not have the library in it.

- **Moving the package** `org.openbukkit.apis` to one of your own is allowed, but not needed: each plugin uses
  the copy in its own jar.
- **Without Gradle:** with Maven, add the library to your local repository with `mvn install:install-file`, name
  it as a normal dependency (scope `compile`, not `system`), and the
  [Shade plugin](https://maven.apache.org/plugins/maven-shade-plugin/) puts it into your jar.

### On a server without it

`PluginApis.available()` says whether the server can do it. You do not have to ask: without it, `has` is
false, `register` and `publish` do nothing, and a call fails with `NOT_AVAILABLE`.

## Offer a function

```java
import org.openbukkit.apis.*;

@Override
public void onEnable() {
    PluginApis.of(this).offer("shop", 1, 0)
            .open("price", call -> new Data().with("price", prices.get(call.request().text("item"))))
            .restricted("give_money", this::giveMoney)
            .register();
}

private Data giveMoney(ApiOffer.Call call) {
    // Read and check everything first, then change something.
    UUID to = call.request().uuid("to");
    long amount = call.request().integer("amount");
    if (amount < 1 || amount > 1_000_000) {
        return new Data().with("given", false);
    }
    give(to, amount);
    return new Data().with("given", true);
}
```

- The name is your plugin's id (`shop`), or your id, `:` and a name of yours (`shop:orders`). The id is
  your plugin's name in lower case, and every other character than `a-z`, `0-9`, `_` and `-` becomes `_`:
  `My Shop` is `my_shop`. `PluginApis.of(this).id()` tells it.
- `1, 0` is the version. Raise the second number when you add a function or a field. Raise the first one
  when a plugin that uses the old version would break.
- `call.caller()` is the id of the plugin that calls. The server says it, so nobody can lie about it.
- A "no" is not an error. Put it in the answer: `given: false`.
- Need time, for example for a database? `openLater` and `restrictedLater` get an `Answer`, which you
  send when you are done, from any thread.
- Your functions run on the main thread. `openAsync` and `restrictedAsync` are for functions that are safe
  on every thread and do not use the world.
- When your plugin is disabled, its functions are gone. Offer them in `onEnable`, then they come back with
  it.

## Open or restricted?

You decide it for every function. There is no third way, so a function without this decision does not
compile.

| | Open | Restricted |
|---|---|---|
| Who may call it | Every plugin | Native and Paper plugins, and the WebAssembly plugins the server owner allows |
| Use it for | What gives the caller no power | Everything else |
| Examples | **Ask for a price**, a player's level that everyone can see, the name of a region | **Give money**, change a price, run a command, tell where a player lives |

Three questions help. One "yes" is enough for **restricted**:

1. Does it change something that belongs to players or to the server?
2. Does it tell something that not every player may know?
3. Does your plugin do something for the caller that the caller may not do itself?

Not sure? Take restricted. You can open a function later without breaking anybody.

Why does it matter? WebAssembly plugins run in a sandbox: they can do only what the server owner allows.
Your plugin has more power. An open function that gives money would hand that power to every plugin in
the sandbox. Native and Paper plugins have no sandbox, so nothing holds them back: also check in a
restricted function what you are asked to do.

## Call a function

```java
PluginApi shop = PluginApis.of(this).find("shop", 1);   // keep it in a field

if (shop.has("price")) {
    Data answer = shop.call("price", new Data().with("item", "diamond"));
    double price = answer.number("price");
}

// Without waiting. The answer comes on the main thread.
shop.callLater("history", new Data().with("item", "diamond"))
        .whenComplete((answer, failure) -> show(answer, failure));
```

- Call from `onEnable` on. The other plugin may come later or be reloaded: `shop` finds it again by itself.
- **On another thread** use `callLater`. `call` never waits for another plugin there: it answers `BUSY`
  when the other plugin is a Java plugin, because its functions run on the main thread, and when a plugin it
  needs is at work. The function did not run then. So the server does not hang when the main thread waits
  for your thread.
- You may wait for the answer of `callLater` with `get()`, but never on the main thread: there it throws an
  exception instead of stopping the server. Do not let the main thread wait for a thread that does it
  either: the answer comes on the main thread.
- `PluginApis.list()` lists everything the plugins of the server offer.

### When a call fails

A `PluginCallException` has a `code()`:

| Code | Did the function run? | What to do |
|---|---|---|
| `BUSY` | No | Use `callLater`, or try again in a later tick |
| `DENIED` | No | The server owner has to allow it; the console names the command |
| `NOT_FOUND`, `DISABLED` | No | The other plugin is not there |
| `LIMIT`, `INVALID_ARGUMENT`, `WRONG_PHASE` | No | Change your call |
| `NOT_AVAILABLE` | No | This server does not connect plugins, for example Paper |
| `UNCLEAR` | **Maybe**, or yes but you cannot read its answer | **Do not call again.** Ask the other plugin what happened |
| `FAILED` | Yes | The function answered an error; the message says why |

**Money and items must never arrive twice.** Neither the server nor this library repeats a call, and after
`UNCLEAR` you must not repeat it either. Send a number of your own with each order
(`"order": "my-menu-1734"`). The other plugin remembers it and ignores a number it already knows. Then you
can ask what became of an order.

**An item in a request is a copy.** Take the item away on your side first, then send it.

## Events

```java
// In the shop, on the main thread. The name begins with your plugin's id.
boolean cancelled = apis.publish("shop:sold", new Data().with("item", "diamond").with("count", 3));

// In another plugin:
apis.on("shop:sold", event -> count(event.data().text("item")));
```

Only events that `shop` really published arrive, and never your own ones. A listener may cancel an event;
the plugin that published it decides what that means. These are not Bukkit events: a Java plugin that
should hear them needs this library too.

Some plugins publish plain text or bytes instead of named fields. `event.bytes()` gives you what they
published, as it is. `event.data()` is for fields and fails with `INVALID_ARGUMENT` when there are none.
If you write a native plugin: publish fields if Java plugins should read your event easily.

## Ask protection plugins

Does your plugin change blocks by itself, like a tree cutter, an area mining tool or a spell? Then ask
first whether the player may do it. One question reaches every protection plugin of the server, whether it
is a Java plugin (WorldGuard), a native one or a WebAssembly one.

```java
Protection protection = PluginApis.of(this).protection();   // keep it in a field

if (protection.available()) {
    boolean allowed = protection.may(
            player.getUniqueId(), Protection.Action.BREAK, block.getLocation(), block.getBlockData());
}
```

| Question | Method |
|---|---|
| A block | `may(player, action, location, blockData)`, or without `blockData` if you do not know the block |
| An entity | `may(player, action, location, entityType, entityUuid)`, for `DAMAGE` and `INTERACT` |
| Many blocks | `mayArea(player, areaAction, corner, oppositeCorner)`, both corners belong to the box |

- The actions are `PLACE`, `BREAK`, `INTERACT`, `DAMAGE` and `ENTER`, for a box `PLACE`, `BREAK` and `EDIT`
  (replace: breaking and placing). The player may be `null`, for example for a machine.
- **Name the block or the entity if you know it.** Some plugins have other rules for chests, doors or
  animals. To place a block, name the new one.
- The plugins are asked one after the other until one allows or refuses. When none of them decides, it is
  allowed. A protection plugin that fails counts as a no; you cannot tell the two apart.
- An answer reserves nothing: ask right before you change something.

### Many blocks

```java
Protection.Area area = protection.mayArea(
        player.getUniqueId(), Protection.AreaAction.BREAK, corner, oppositeCorner);

if (area.allows(x, y, z)) {   // false outside the box
    // ...
}
```

`area.allowed()` says whether the whole box is allowed, `area.refusedCount()` how many blocks are not. A box
has at most 131,072 blocks (`Protection.MAX_AREA`, a chunk 512 blocks high); a larger one fails with `LIMIT`,
so ask for its parts. Some protection plugins are asked for each block, so ask for large boxes on another
thread. A plugin may be stricter for a box than for a single block, or more lenient for players with a
permission for such tools: do not ask `may` for the same blocks as well.

### When there is no answer

Then the question throws a `PluginCallException`. **It never says "allowed".** Take it as a no, or ask again:
a question changes nothing.

| Code | Why | What to do |
|---|---|---|
| `NOT_AVAILABLE` | The server cannot do it, for example Paper; `protection.available()` is `false` | Ask the protection plugins you know, as you do on Paper |
| `BUSY` | You asked on another thread, and a protection plugin would have to wait | Ask again later, or on the main thread |
| `WRONG_PHASE` | Too early | Ask from `onEnable` on |
| `DISABLED` | Your plugin is disabled | Stop |
| `LIMIT`, `INVALID_ARGUMENT` | The box is too large, or the question is wrong | Change your question |

You may ask on every thread. Off the main thread a question never waits for another thread, so the server
does not hang when the main thread waits for yours.

## Edits of native plugins

A native world editor changes many blocks at once, without a Bukkit event for each. The layer tells these
Java plugins about it. It costs nothing when they are not installed.

- **WorldGuard** answers for a whole box at once: refused are exactly the blocks where the player may not
  build. When it cannot answer, the whole box is refused.
- **CoreProtect** records each changed block as removed and placed, by the player the editor names. Without
  a player the name is `#` and the id of the editor, for example `/co rollback u:#my-editor t:1h r:#global`.

CoreProtect's API takes blocks, not everything in them. A rollback brings back shulker boxes with their items,
banners with their patterns, heads, spawners and command blocks. **It does not bring back:**

- the items of chests, barrels, furnaces and other containers: they come back empty
- the text of signs, and other data of a block
- changes inside a container or sign whose block stays the same, containers that are only turned, and biomes:
  they are not recorded

Use the undo of the editor for these. Edits that Java plugins make themselves are not recorded this way:
CoreProtect has its own link to WorldEdit and FastAsyncWorldEdit.

## Functions for AI agents

A server owner may let an AI agent help on the server: "What does a diamond cost in the shop? Make it
cheaper." A plugin that connects AI agents finds your functions by itself when you offer them with
`offerTools()`. The two plugins do not have to know each other, and yours works the same when nobody reads
its functions.

```java
// In onEnable:
Data item = new Data().with("type", "string").with("description", "The item, for example minecraft:diamond.");
Data price = new Data().with("type", "number").with("minimum", 0)
        .with("description", "Coins for one piece, for example 12.5.");
PluginApis.of(this).offerTools()
        .tool(
                Tool.read("get_price", "Tells what an item costs in the shop, in coins for one piece.")
                        .input(new Data()
                                .with("type", "object")
                                .with("properties", new Data().with("item", item))
                                .with("required", List.of("item"))),
                call -> {
                    Double coins = prices.get(call.request().text("item"));
                    return coins != null
                            ? Reply.done(new Data().with("price", coins))
                            : Reply.refused("not-found", "The shop does not sell this item.");
                })
        .tool(
                Tool.change("set_price", "Sets what an item costs. Answers the old and the new price.")
                        .undo()
                        .input(new Data()
                                .with("type", "object")
                                .with("properties", new Data().with("item", item).with("price", price))
                                .with("required", List.of("item", "price"))),
                call -> {
                    // Any plugin can call this, so check everything here, too.
                    double coins = call.request().number("price");
                    if (!(coins >= 0 && coins <= 1_000_000)) {
                        return Reply.refused("limit", "The price must be from 0 to 1000000.");
                    }
                    Double old = prices.put(call.request().text("item"), coins);
                    return Reply.done(new Data().with("old", old).with("new", coins));
                })
        .register();
```

- `input` is a [JSON Schema](https://json-schema.org) of the request.
- **Open or restricted** follows from the class: `Tool.read` is open, or restricted with `isPrivate()`;
  `Tool.change` and `Tool.danger` are always restricted.
- **A mistake in a description** makes `register` throw an exception that names the tool, the field and the
  reason, also on Paper.
- `Reply.ask(..)` asks a person first. After a yes the same request comes again and `call.confirmed()` is
  `true`. It is `false` where nobody vouches for it.
- **Work that takes time:** `toolLater` for up to 30 seconds. For longer work `Tool.givesOrders()`,
  `Reply.order(id)` and `orders(..)`, which tells how far it is.
- **Text written by players,** such as chat or signs: `Tool.foreign()`, and put it into fields of its own.
- **Limits:** an agent may be bound to a player, an area or a number of blocks. Name with
  `Tool.heeds(Bound.AREA, Bound.BLOCKS)` what your tool looks at (`call.player()`, `call.area()`,
  `call.blocks()`). A call with any other limit is refused before your tool runs. `Tool.read` keeps to an area
  and a number of blocks by itself. A tool that names `Bound.PLAYER` is always restricted. More:
  [Limits](https://github.com/hthoene/soulshale/blob/dev/docs/plugins-calls.md#limits).
- **A field that names a world** stands at the top of `input` with `"format": "world"`.

What makes a good tool, and what never to offer:
[Tools for AI agents](https://github.com/hthoene/soulshale/blob/dev/docs/plugins-agents.md#tools-for-ai-agents).

## What you can send

`Data` holds named fields: `null`, `true` and `false`, whole numbers (64 bits), numbers with a fraction,
text, bytes, lists and fields inside a field (another `Data` or a `Map`). A UUID becomes a text. A request
and an answer hold at most 1 MiB each. Never send worlds, players or items themselves: they mean nothing in
another plugin.

### Read and write fields

`with(name, value)` sets a field and gives the same `Data` back, so you can write several in a row. These
methods read what another plugin sent you:

| Method | Gives | Field is missing or `null` | Field is of another kind |
|---|---|---|---|
| `get(name)` | The value as it is (`Object`) | `null` | Gives it, whatever it is |
| `text(name)` | `String` | Exception | Exception |
| `integer(name)` | `long` | Exception | Exception, also for `3.0` |
| `number(name)` | `double`, also from a whole number | Exception | Exception |
| `bool(name)` | `boolean` | Exception | Exception |
| `uuid(name)` | `UUID`, from its text | Exception | Exception, also for a text that is no UUID |
| `list(name)` | `List<?>` | Exception | Exception |
| `data(name)` | `Data`, the fields inside the field | Exception | Exception |
| `fields()` | `Map<String, Object>` with all fields | An empty map when there are no fields | – |

- The exception is a `PluginCallException`. Its message names the field, and its code says where you read:

| You read | Code | What it means |
|---|---|---|
| The answer of a call | `UNCLEAR` | The function ran, but its answer is not what you expect. **Do not call again** |
| A request, in your own function | `INVALID_ARGUMENT` | You need not catch it: the caller gets `FAILED` with that message |
| An event | `INVALID_ARGUMENT` | The event does not have this field |

- **Read the whole request before you change something.** The caller never learns from the code how far your
  function came: `FAILED` only says that it ran.
- **With the library of 0.1.61 and older** a field you cannot read in an answer has the code
  `INVALID_ARGUMENT`, too. Do not take it for a call that did not happen. Build your plugin with a newer library
  to get `UNCLEAR`.
- `get`, `list` and `fields` give whole numbers as `Long`, numbers with a fraction as `Double`, a UUID as
  `String` and fields inside a field as `Data`. For bytes: `if (data.get("image") instanceof byte[] image)`.
- `with` takes every value. One that cannot be sent, such as a `Player`, fails with `INVALID_ARGUMENT` when
  you send it.
- `fields()` is not a copy: what you change in the map changes the `Data`.

A field that is new in your answer breaks nobody: the others do not read it. A new field in a request must
be optional: look at `get("count")` first, it is `null` when the field is missing.

### What a call tells your function

Your function gets an `ApiOffer.Call`. None of its values is ever `null`.

| Method | Gives |
|---|---|
| `request()` | The `Data` the caller sent |
| `caller()` | The id of the plugin that calls (`String`), for example `my_menu` |
| `callerKind()` | What kind of plugin that is: `NATIVE`, `SANDBOXED` (WebAssembly) or `HOSTED` (for example a Paper plugin) |

A function of `openLater` or `restrictedLater` also gets an `ApiOffer.Answer`. Use one of the two methods, once,
within 30 seconds; after that the caller gets `UNCLEAR`.

| Method | Does |
|---|---|
| `send(data)` | Sends the answer. `false` when the caller no longer waits or already has one |
| `fail(why)` | The caller gets `FAILED` with this text. `false` as above |

### The same for every kind of plugin

The bytes are the same for every kind of plugin:
[Functions other plugins call](https://github.com/hthoene/soulshale/blob/dev/docs/plugins-calls.md#what-you-can-send).
