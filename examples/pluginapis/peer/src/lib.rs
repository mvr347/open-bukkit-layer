// SPDX-License-Identifier: GPL-3.0-only
//! A plugin of scripts/plugin-apis-test.sh, built as the native plugin `apis-rust` and as the
//! WebAssembly plugin `apis-wasm`: it offers functions and calls those of the other plugins, also
//! for whoever asks it to (`relay`), so that calls go in every direction and in circles.
//!
//! Each `order` has a number. The plugin that takes it writes the number to `ran.txt` of its data
//! folder before it does anything, the one that gives it writes the number and how the call ended to
//! `sent.txt`. So the test sees whether an order ran twice, or ran although its caller was told that
//! it did not.

#![forbid(unsafe_code)]

use std::io::Write;
use std::sync::Arc;
use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

use soulshale_plugin::calls::{Data, PluginApi, PluginKind};
use soulshale_plugin::prelude::*;
use soulshale_plugin::{ErrorCode, World, data, info, scheduler};
#[cfg(target_arch = "wasm32")]
use soulshale_wasm_guest as _;

const WASM: bool = cfg!(target_arch = "wasm32");
const ID: &str = if WASM { "apis-wasm" } else { "apis-rust" };
const OTHER: &str = if WASM { "apis-rust" } else { "apis-wasm" };
const SOLD: &str = if WASM { "apis-wasm:sold" } else { "apis-rust:sold" };
/// A second WebAssembly plugin, only there while the costs are measured (`plugin-apis-test.sh`
/// builds it from this source with this id in place of the first one's).
const SECOND: &str = "apis-wasm-2";

/// The plugins it calls.
static APIS: [PluginApi; 5] = [
    PluginApi::new("apisshop", (1, 0)),
    PluginApi::new(OTHER, (1, 0)),
    PluginApi::new("apis-native", (1, 0)),
    PluginApi::new(ID, (1, 0)),
    PluginApi::new(SECOND, (1, 0)),
];
const NAMES: [&str; 5] = ["apisshop", OTHER, "apis-native", ID, SECOND];

/// The number of the last order.
static ORDERS: AtomicU64 = AtomicU64::new(0);

struct Peer {
    heard: Vec<Data>,
}

fn api(name: &str) -> Result<&'static PluginApi> {
    let at = NAMES.iter().position(|n| *n == name);
    at.map(|i| &APIS[i])
        .ok_or_else(|| Error::new(ErrorCode::InvalidArgument, format!("which API is {name}?")))
}

fn code<T>(result: &Result<T>) -> String {
    match result {
        Ok(_) => "Ok".to_owned(),
        Err(e) => format!("{:?}", e.code()),
    }
}

/// How a call ended, as an answer.
fn outcome(result: Result<Data>) -> Data {
    let code = code(&result);
    match result {
        Ok(answer) => data!({ "code": code, "answer": answer }),
        Err(e) => data!({ "code": code, "error": e.message().unwrap_or_default() }),
    }
}

/// Appends a line to a file of the plugin's folder.
fn write(file: &str, line: &str) -> Result<()> {
    let folder = soulshale_plugin::data_dir()?;
    std::fs::create_dir_all(&folder)
        .and_then(|()| std::fs::OpenOptions::new().append(true).create(true).open(folder.join(file)))
        .and_then(|mut f| f.write_all(format!("{line}\n").as_bytes()))
        .map_err(|e| Error::new(ErrorCode::Other, format!("{file}: {e}")))
}

/// Takes an order: writes it down, then does what it says.
fn order(request: &Data, ctx: &Ctx<'_>, caller: &str) -> Result<Data> {
    write("ran.txt", &request.get::<String>("order")?)?;
    match request.get::<Option<String>>("do")?.as_deref() {
        Some("error") => Err(Error::new(ErrorCode::Busy, "the till is jammed")),
        Some("panic") => panic!("the till exploded"),
        // Back into the caller, which is in this call.
        Some("circle") => {
            send(api(caller)?, ctx, "ok")?;
            Ok(data!({ "taken": true }))
        }
        _ => Ok(data!({ "taken": true })),
    }
}

fn new_order() -> String {
    static START: std::sync::OnceLock<u128> = std::sync::OnceLock::new();
    let start = START.get_or_init(|| {
        let now = SystemTime::now().duration_since(UNIX_EPOCH);
        now.map_or(0, |d| d.as_nanos())
    });
    format!("{ID}-{start}-{}", ORDERS.fetch_add(1, Ordering::Relaxed))
}

/// Gives an order and writes down how the call ended.
fn send(to: &PluginApi, ctx: &Ctx<'_>, what: &str) -> Result<()> {
    let order = new_order();
    let answer = to.call(ctx, "order", data!({ "order": order.as_str(), "do": what }));
    write("sent.txt", &format!("{order} {} call", code(&answer)))
}

fn send_later(to: &PluginApi, what: &str) -> Result<()> {
    let order = new_order();
    let request = data!({ "order": order.as_str(), "do": what });
    let name = order.clone();
    let asked = to.call_later(Owner::Global, "order", request, move |_, answer| {
        write("sent.txt", &format!("{name} {} call_later", code(&answer)))
    });
    match asked {
        Ok(()) => Ok(()),
        Err(e) => write("sent.txt", &format!("{order} {:?} call_later", e.code())),
    }
}

/// Gives orders to the other plugins for `ticks` ticks, in every world and on the global thread at
/// the same time.
fn storm(ticks: u32) -> Result<()> {
    let mut owners = vec![Owner::Global];
    owners.extend(World::all()?.iter().map(|w| Owner::World(w.0)));
    let running = Arc::new(AtomicU32::new(u32::try_from(owners.len()).unwrap_or(0)));
    for (at, owner) in owners.into_iter().enumerate() {
        let (tick, running) = (AtomicU32::new(0), Arc::clone(&running));
        scheduler::every(owner, 1, 1, move |ctx| {
            let tick = tick.fetch_add(1, Ordering::Relaxed);
            if tick == ticks && running.fetch_sub(1, Ordering::Relaxed) == 1 {
                info!("the storm is over");
            }
            if tick >= ticks {
                return Ok(());
            }
            for i in 0..6 {
                let turn = tick as usize * 6 + i + at;
                let to = &APIS[turn % 2];
                let what = ["ok", "circle", "ok", "error", "ok"][turn % 5];
                if turn % 3 == 0 {
                    send_later(to, what)?;
                } else {
                    send(to, ctx, what)?;
                }
            }
            Ok(())
        })?;
    }
    Ok(())
}

/// The nanoseconds of one call, over `times` calls.
fn bench(ctx: &Ctx<'_>, request: &Data) -> Result<Data> {
    let (to, function) = (api(&request.get::<String>("api")?)?, request.get::<String>("function")?);
    let (times, data) = (request.get::<i64>("times")?, request.get::<Data>("data")?);
    let start = Instant::now();
    for _ in 0..times {
        to.call(ctx, &function, data.clone())?;
    }
    let nanos = i64::try_from(start.elapsed().as_nanos()).unwrap_or(i64::MAX);
    Ok(data!({ "nanos": nanos / times.max(1) }))
}

impl Plugin for Peer {
    fn load(load: &mut Load<Self>) -> Result<Self> {
        load.offer(ID, (1, 0))
            .open("price", |_, _, call| {
                let item: String = call.get("item")?;
                let price = (item == "diamond").then_some(12.5);
                let kind = match call.caller_kind() {
                    PluginKind::Native => "NATIVE",
                    PluginKind::Sandboxed => "SANDBOXED",
                    _ => "HOSTED",
                };
                Ok(data!({ "price": price, "caller": call.caller(), "kind": kind }))
            })
            .restricted("give_money", |_, _, call| {
                Ok(data!({ "given": call.get::<i64>("amount")? > 0 }))
            })
            .open("echo", |_, _, call| Ok(call.data().clone()))
            .open("order", |_, ctx, call| order(call.data(), ctx, call.caller()))
            .open_later("slow", |_, _, call, answer| {
                let caller = call.caller().to_owned();
                scheduler::run_on(Owner::Global, 3, move |_| answer.send(Ok(data!({ "caller": caller }))))?;
                Ok(())
            })
            .restricted("relay", |_, ctx, call| {
                let to = api(&call.get::<String>("api")?)?;
                Ok(outcome(to.call(ctx, &call.get::<String>("function")?, call.get::<Data>("data")?)))
            })
            .restricted("relay_later", |_, _, call| {
                let (to, function): (String, String) = (call.get("api")?, call.get("function")?);
                let what = format!("later {to}.{function}");
                let asked = api(&to)?.call_later(Owner::Global, &function, call.get::<Data>("data")?, move |_, answer| {
                    info!("{what}: {:?}", outcome(answer));
                    Ok(())
                });
                Ok(data!({ "code": code(&asked) }))
            })
            .restricted("publish", |_, ctx, call| {
                Ok(data!({ "cancelled": ctx.publish(SOLD, call.data().clone())? }))
            })
            .restricted("heard", |peer, _, _| {
                Ok(data!({ "events": std::mem::take(&mut peer.heard) }))
            })
            .restricted("storm", |_, _, call| {
                storm(call.get("ticks")?)?;
                Ok(data!({}))
            })
            .restricted("bench", |_, ctx, call| bench(ctx, call.data()))
            .register()?;
        for name in ["apisshop:sold", "apis-native:sold", "apis-rust:sold", "apis-wasm:sold"] {
            load.on_plugin_event(name, move |peer, _, event| {
                let item: String = event.get("item")?;
                peer.heard.push(Data::from(format!("{name} {item}")));
                if item == "obsidian" {
                    event.cancel();
                }
                Ok(())
            })?;
        }
        Ok(Peer { heard: Vec::new() })
    }
}

soulshale_plugin::export_plugin!(Peer);
