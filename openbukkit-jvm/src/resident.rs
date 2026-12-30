//! How much of an address range is in memory: the Java heap is reserved in steps, and what no
//! object reached yet takes no memory.

/// Bytes the system is asked about at once.
const STEP: usize = 1 << 30;

/// The bytes of the `len` bytes at `start` (both multiples of the page size) that are in memory;
/// -1 when the system does not tell. Java calls it (`org.openbukkit.jvm.Native.resident`); it
/// reads nothing in the range, so any address is allowed.
pub(crate) extern "C" fn resident(start: usize, len: usize) -> i64 {
    let Some(page) = page_size() else {
        return -1;
    };
    let Some(end) = start.checked_add(len) else {
        return -1;
    };
    if !start.is_multiple_of(page) || !len.is_multiple_of(page) {
        return -1;
    }
    let mut pages = 0;
    for at in (start..end).step_by(STEP) {
        match pages_in_memory(at, STEP.min(end - at), page) {
            Some(n) => pages += n,
            None => return -1,
        }
    }
    i64::try_from(pages * page).unwrap_or(-1)
}

#[cfg(unix)]
fn page_size() -> Option<usize> {
    // SAFETY: no preconditions.
    usize::try_from(unsafe { libc::sysconf(libc::_SC_PAGESIZE) })
        .ok()
        .filter(|&page| page > 0)
}

#[cfg(unix)]
fn pages_in_memory(start: usize, len: usize, page: usize) -> Option<usize> {
    let mut pages = vec![0u8; len.div_ceil(page)];
    // SAFETY: only looks up the range's pages; the result has one byte for each of them.
    let told = unsafe {
        libc::mincore(
            std::ptr::without_provenance_mut(start),
            len,
            pages.as_mut_ptr().cast(),
        )
    };
    (told == 0).then(|| pages.iter().filter(|&&p| p & 1 != 0).count())
}

#[cfg(windows)]
fn page_size() -> Option<usize> {
    use windows_sys::Win32::System::SystemInformation::{GetSystemInfo, SYSTEM_INFO};
    // SAFETY: a plain C struct for which all zero bytes are valid, filled by the call.
    let info: SYSTEM_INFO = unsafe {
        let mut info = std::mem::zeroed();
        GetSystemInfo(&raw mut info);
        info
    };
    usize::try_from(info.dwPageSize).ok().filter(|&p| p > 0)
}

#[cfg(windows)]
fn pages_in_memory(start: usize, len: usize, page: usize) -> Option<usize> {
    /// `PSAPI_WORKING_SET_EX_INFORMATION`: an address, then what the system tells of its page.
    #[repr(C)]
    #[derive(Clone, Copy)]
    struct Page {
        address: usize,
        attributes: usize,
    }
    /// Pages asked about in one call.
    const PAGES: usize = 1 << 14;
    let mut asked = vec![
        Page {
            address: 0,
            attributes: 0
        };
        PAGES.min(len.div_ceil(page))
    ];
    let (mut at, end, mut found) = (start, start + len, 0);
    while at < end {
        let count = asked.len().min((end - at).div_ceil(page));
        for (i, p) in asked[..count].iter_mut().enumerate() {
            *p = Page {
                address: at + i * page,
                attributes: 0,
            };
        }
        let size = u32::try_from(count * size_of::<Page>()).ok()?;
        // SAFETY: the pseudo handle of the own process, and a buffer of `size` bytes.
        let ok = unsafe {
            windows_sys::Win32::System::ProcessStatus::K32QueryWorkingSetEx(
                windows_sys::Win32::System::Threading::GetCurrentProcess(),
                asked.as_mut_ptr().cast(),
                size,
            )
        };
        if ok == 0 {
            return None;
        }
        // The lowest bit says whether the page is in the working set.
        found += asked[..count]
            .iter()
            .filter(|p| p.attributes & 1 != 0)
            .count();
        at += count * page;
    }
    Some(found)
}

#[cfg(all(test, unix))]
mod tests {
    use super::*;

    #[test]
    fn counts_only_touched_pages() {
        let page = page_size().unwrap();
        let len = 64 * page;
        // SAFETY: a fresh private mapping, written within its bounds and unmapped once.
        unsafe {
            let map = libc::mmap(
                std::ptr::null_mut(),
                len,
                libc::PROT_READ | libc::PROT_WRITE,
                libc::MAP_PRIVATE | libc::MAP_ANON,
                -1,
                0,
            );
            assert_ne!(map, libc::MAP_FAILED);
            #[cfg(target_os = "linux")]
            libc::madvise(map, len, libc::MADV_NOHUGEPAGE);
            assert_eq!(resident(map.addr(), len), 0);
            for i in 0..3 {
                map.cast::<u8>().add(i * 2 * page).write_volatile(1);
            }
            assert_eq!(resident(map.addr(), len), i64::try_from(3 * page).unwrap());
            assert_eq!(resident(map.addr() + 1, len), -1);
            libc::munmap(map, len);
        }
    }
}
