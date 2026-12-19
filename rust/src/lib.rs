//! Kotlin bindings for the Vault Stickies sync engine (`vault-stickies-sync`).
//!
//! The Android app calls these functions on a background thread. Notes in a
//! folder picked through the Storage Access Framework are reached through
//! [`NoteFolder`], which Kotlin implements; notes in the app's own storage are
//! read directly from disk ([`sync_dir`]).

use std::path::Path;
use std::sync::Arc;

use vault_stickies_sync::peer::{PairLink, PeerRemote};
use vault_stickies_sync::remote::folder::PEER_PREFIX;
use vault_stickies_sync::setup::{self, RemoteSettings as CoreRemote};
use vault_stickies_sync::{LocalEntry, LocalStore, Remote, SyncConfig, SyncError, SyncReport, SyncState};

uniffi::setup_scaffolding!();

// ---------------------------------------------------------------- errors

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum SyncException {
    /// No connection, timeouts: worth retrying later, quietly.
    #[error("{msg}")]
    Offline { msg: String },
    /// The server refused the login, or the encryption password is wrong.
    #[error("{msg}")]
    Auth { msg: String },
    /// Something in the settings is missing or wrong.
    #[error("{msg}")]
    Settings { msg: String },
    #[error("{msg}")]
    Failed { msg: String },
}

impl From<SyncError> for SyncException {
    fn from(e: SyncError) -> Self {
        let msg = e.to_string();
        match e {
            SyncError::Network(_) => SyncException::Offline { msg },
            SyncError::Http { status: 401 | 403, what } if what.contains("paired") => SyncException::Auth {
                msg: "This phone is no longer paired with the computer. Pair it again from the desktop app's Settings → Phones.".into(),
            },
            SyncError::Http { status: 401 | 403, .. } => SyncException::Auth {
                msg: "The server refused the login. Check the username and password.".into(),
            },
            SyncError::WrongPassword => SyncException::Auth { msg },
            SyncError::RemoteLooksEmpty(_) => SyncException::Settings { msg },
            _ => SyncException::Failed { msg },
        }
    }
}

impl From<uniffi::UnexpectedUniFFICallbackError> for SyncException {
    fn from(e: uniffi::UnexpectedUniFFICallbackError) -> Self {
        SyncException::Failed { msg: e.reason }
    }
}

fn settings_err(msg: String) -> SyncException {
    SyncException::Settings { msg }
}

// ---------------------------------------------------------------- the notes folder

#[derive(Debug, Clone, uniffi::Record)]
pub struct LocalFile {
    pub name: String,
    pub size: u64,
    /// Milliseconds since the epoch.
    pub mtime: i64,
}

/// The notes folder, implemented in Kotlin (Storage Access Framework).
/// Names are file names in the folder, such as `Groceries.md`.
#[uniffi::export(with_foreign)]
pub trait NoteFolder: Send + Sync {
    /// Top-level `.md` files (others are ignored anyway).
    fn list(&self) -> Result<Vec<LocalFile>, SyncException>;
    fn read(&self, name: String) -> Result<Vec<u8>, SyncException>;
    /// Creates or replaces the file.
    fn write(&self, name: String, data: Vec<u8>) -> Result<LocalFile, SyncException>;
    /// Moves the note to the folder's `.trash`, as deleting a note in the app does.
    fn trash(&self, name: String) -> Result<(), SyncException>;
    fn stat(&self, name: String) -> Option<LocalFile>;
}

struct ForeignStore(Arc<dyn NoteFolder>);

fn io_err(e: SyncException) -> SyncError {
    SyncError::Other(format!("notes folder: {e}"))
}

fn entry(f: LocalFile) -> LocalEntry {
    LocalEntry { name: f.name, size: f.size, mtime: f.mtime }
}

impl LocalStore for ForeignStore {
    fn list(&self) -> vault_stickies_sync::Result<Vec<LocalEntry>> {
        Ok(self.0.list().map_err(io_err)?.into_iter().map(entry).collect())
    }
    fn read(&self, name: &str) -> vault_stickies_sync::Result<Vec<u8>> {
        self.0.read(name.to_string()).map_err(io_err)
    }
    fn write(&self, name: &str, data: &[u8]) -> vault_stickies_sync::Result<LocalEntry> {
        self.0.write(name.to_string(), data.to_vec()).map(entry).map_err(io_err)
    }
    fn trash(&self, name: &str) -> vault_stickies_sync::Result<()> {
        self.0.trash(name.to_string()).map_err(io_err)
    }
    fn exists(&self, name: &str) -> bool {
        self.0.stat(name.to_string()).is_some()
    }
    fn stat(&self, name: &str) -> Option<LocalEntry> {
        self.0.stat(name.to_string()).map(entry)
    }
}

// ---------------------------------------------------------------- settings

/// A remote as the settings screen describes it, passwords included.
#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct RemoteSettings {
    /// "webdav" or "s3".
    pub backend: String,
    pub webdav_url: String,
    pub webdav_user: String,
    pub webdav_password: String,
    /// Folder on the server holding the vault (Remotely Sync's base dir).
    pub webdav_dir: String,
    pub s3_endpoint: String,
    pub s3_region: String,
    pub s3_bucket: String,
    pub s3_key_id: String,
    pub s3_secret: String,
    pub s3_path_style: bool,
    /// A paired computer ("peer"): `host:port` addresses, comma-separated.
    pub peer_addrs: String,
    pub peer_fingerprint: String,
    pub peer_token: String,
}

impl From<RemoteSettings> for CoreRemote {
    fn from(r: RemoteSettings) -> Self {
        CoreRemote {
            backend: r.backend,
            webdav_url: r.webdav_url,
            webdav_user: r.webdav_user,
            webdav_password: r.webdav_password,
            webdav_dir: r.webdav_dir,
            s3_endpoint: r.s3_endpoint,
            s3_region: r.s3_region,
            s3_bucket: r.s3_bucket,
            s3_key_id: r.s3_key_id,
            s3_secret: r.s3_secret,
            s3_path_style: r.s3_path_style,
            peer_addrs: r.peer_addrs,
            peer_fingerprint: r.peer_fingerprint,
            peer_token: r.peer_token,
            peer_device: String::new(),
        }
    }
}

impl From<CoreRemote> for RemoteSettings {
    fn from(r: CoreRemote) -> Self {
        RemoteSettings {
            backend: r.backend,
            webdav_url: r.webdav_url,
            webdav_user: r.webdav_user,
            webdav_password: r.webdav_password,
            webdav_dir: r.webdav_dir,
            s3_endpoint: r.s3_endpoint,
            s3_region: r.s3_region,
            s3_bucket: r.s3_bucket,
            s3_key_id: r.s3_key_id,
            s3_secret: r.s3_secret,
            s3_path_style: r.s3_path_style,
            peer_addrs: r.peer_addrs,
            peer_fingerprint: r.peer_fingerprint,
            peer_token: r.peer_token,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncOptions {
    /// The notes folder's path inside the vault, e.g. "Sticky".
    pub vault_path: String,
    /// The plugin's encryption password; empty for none.
    pub e2e_password: String,
    /// Names conflict copies, e.g. "Pixel 9".
    pub device: String,
    /// Identifies the local folder. When it changes, the sync starts over
    /// instead of taking a different folder's notes as deleted.
    pub local_id: String,
    /// The state file of the other route syncing this folder (the computer
    /// at home, a server when away); empty when there is only one. It lets
    /// the first sync over one route tell a stale copy from a real edit.
    pub sibling_state_path: String,
    /// The plugin's encryption method: "rclone-base64" (Remotely Save's
    /// default) or "openssl-base64" (Remotely Sync); empty means openssl.
    #[uniffi(default = "")]
    pub e2e_method: String,
}

/// A remote ready to sync with. A paired computer is asked hello first: that
/// checks the pairing, tells it this phone's name, and the sync state follows
/// the computer's notes folder.
enum Built {
    Server(Box<dyn Remote>),
    Peer(PeerRemote),
}

impl Built {
    fn remote(&self) -> &dyn Remote {
        match self {
            Built::Server(r) => &**r,
            Built::Peer(p) => p,
        }
    }
    fn peer_addr(&self) -> Option<String> {
        match self {
            Built::Peer(p) => p.working_addr(),
            Built::Server(_) => None,
        }
    }
}

fn core_settings(remote: RemoteSettings, opts: &SyncOptions) -> CoreRemote {
    let mut c: CoreRemote = remote.into();
    c.peer_device = opts.device.clone();
    c
}

fn job(remote: RemoteSettings, opts: &SyncOptions) -> Result<(Built, SyncConfig), SyncException> {
    let c = core_settings(remote, opts);
    if c.backend == "peer" {
        let peer = setup::build_peer(&c).map_err(settings_err)?;
        let hello = peer.hello()?;
        let id = setup::peer_id(&c, &hello);
        // Peers talk over TLS: no note encryption, the computer's folder layout.
        let cfg = SyncConfig::new(PEER_PREFIX, "", &opts.device, &format!("{id}|{}", opts.local_id));
        return Ok((Built::Peer(peer), cfg));
    }
    let (r, id) = setup::build_remote(&c).map_err(settings_err)?;
    let cfg = SyncConfig::new(&opts.vault_path, &opts.e2e_password, &opts.device, &format!("{id}|{}", opts.local_id)).with_method(&opts.e2e_method);
    Ok((Built::Server(r), cfg))
}

// ---------------------------------------------------------------- results

#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncResult {
    pub uploaded: Vec<String>,
    pub downloaded: Vec<String>,
    /// Deleted on another device; moved to `.trash` here.
    pub trashed: Vec<String>,
    pub deleted_remote: Vec<String>,
    pub merged: Vec<String>,
    /// Conflict copies made.
    pub conflicts: Vec<String>,
    /// Notes on this device changed: refresh the board and widgets.
    pub changed_local: bool,
    /// A short note for the user, when there is something to say.
    pub summary: Option<String>,
    pub finished_at: i64,
    /// With a paired computer: the address that answered, to try first next time.
    pub peer_addr: Option<String>,
}

fn result(r: SyncReport) -> SyncResult {
    let mut parts = Vec::new();
    if !r.conflicts.is_empty() {
        parts.push(format!("Kept both versions of a note edited in two places: {}", r.conflicts.join(", ")));
    }
    if !r.trashed_local.is_empty() {
        parts.push(format!("Moved to Trash (deleted on another device): {}", r.trashed_local.join(", ")));
    }
    SyncResult {
        changed_local: r.changed_local(),
        uploaded: r.uploaded,
        downloaded: r.downloaded,
        trashed: r.trashed_local,
        deleted_remote: r.deleted_remote,
        merged: r.merged,
        conflicts: r.conflicts,
        summary: if parts.is_empty() { None } else { Some(parts.join(". ")) },
        finished_at: now_ms(),
        peer_addr: None,
    }
}

fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

fn run(store: &dyn LocalStore, remote: RemoteSettings, opts: SyncOptions, state_path: &str) -> Result<SyncResult, SyncException> {
    let (r, cfg) = job(remote, &opts)?;
    let path = Path::new(state_path);
    let mut state = SyncState::load(path).map_err(SyncException::from)?;
    let sibling = match opts.sibling_state_path.as_str() {
        "" => None,
        p => SyncState::load(Path::new(p)).ok(),
    };
    let res = vault_stickies_sync::sync_with_sibling(store, r.remote(), &cfg, &mut state, sibling.as_ref());
    // Saved even after an error: what did sync is remembered.
    state.save(path).map_err(SyncException::from)?;
    let mut out = result(res?);
    out.peer_addr = r.peer_addr();
    Ok(out)
}

// ---------------------------------------------------------------- exported functions

/// Syncs a folder reached through Kotlin (a picked SAF folder).
#[uniffi::export]
pub fn sync_folder(folder: Arc<dyn NoteFolder>, remote: RemoteSettings, opts: SyncOptions, state_path: String) -> Result<SyncResult, SyncException> {
    run(&ForeignStore(folder), remote, opts, &state_path)
}

/// Syncs a plain directory (the app's own storage).
#[uniffi::export]
pub fn sync_dir(dir: String, remote: RemoteSettings, opts: SyncOptions, state_path: String) -> Result<SyncResult, SyncException> {
    run(&vault_stickies_sync::FsStore::new(dir), remote, opts, &state_path)
}

/// One cheap request: is there anything new on the remote since the last sync?
#[uniffi::export]
pub fn remote_has_changes(remote: RemoteSettings, opts: SyncOptions, state_path: String) -> Result<bool, SyncException> {
    let (r, cfg) = job(remote, &opts)?;
    let state = SyncState::load(Path::new(&state_path)).map_err(SyncException::from)?;
    Ok(vault_stickies_sync::remote_changed(r.remote(), &cfg, &state)?)
}

/// The settings screen's "Test connection". Changes nothing.
#[uniffi::export]
pub fn test_connection(remote: RemoteSettings, opts: SyncOptions) -> Result<String, SyncException> {
    let (r, cfg) = job(remote, &opts)?;
    let r = r.remote();
    setup::test_connection(r, &cfg).map_err(|msg| {
        if msg.contains("401") || msg.contains("403") {
            SyncException::Auth { msg: "The server refused the login. Check the username and password.".into() }
        } else {
            SyncException::Failed { msg }
        }
    })
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ImportedSettings {
    /// `backend` is set when the link says which service; the connection
    /// fields only when `connection` is true.
    pub remote: RemoteSettings,
    /// The link has the connection (Remotely Save exports it in its own part).
    pub connection: bool,
    /// The encryption password, when the link has it (empty: not encrypted).
    pub e2e_password: Option<String>,
    /// The encryption method, when the link has it.
    pub e2e_method: Option<String>,
    /// The vault the settings were exported from.
    pub vault: String,
    pub warnings: Vec<String>,
}

/// Reads a settings link from Remotely Save (one part) or Remotely Sync.
#[uniffi::export]
pub fn import_remotely_sync_link(link: String) -> Result<ImportedSettings, SyncException> {
    let i = setup::import_remotely_sync_link(&link).map_err(settings_err)?;
    Ok(ImportedSettings {
        remote: i.remote.into(),
        connection: i.connection,
        e2e_password: i.e2e_password,
        e2e_method: i.e2e_method,
        vault: i.vault,
        warnings: i.warnings,
    })
}

// ---------------------------------------------------------------- paired computer

/// What a computer's pairing link (its QR code) holds.
#[derive(Debug, Clone, uniffi::Record)]
pub struct PairInfo {
    pub name: String,
    pub id: String,
    pub fingerprint: String,
    pub token: String,
    pub addrs: Vec<String>,
}

/// Reads `vaultstickies://pair?...`.
#[uniffi::export]
pub fn parse_pair_link(link: String) -> Result<PairInfo, SyncException> {
    let p = PairLink::parse(&link).map_err(|e| settings_err(e.to_string()))?;
    Ok(PairInfo { name: p.name, id: p.id, fingerprint: p.fingerprint, token: p.token, addrs: p.addrs })
}

/// The computer's name, after checking the pairing. `device` is this phone's name.
#[uniffi::export]
pub fn peer_hello(remote: RemoteSettings, device: String) -> Result<String, SyncException> {
    let mut c: CoreRemote = remote.into();
    c.peer_device = device;
    let peer = setup::build_peer(&c).map_err(settings_err)?;
    Ok(peer.hello()?.name)
}

/// Waits up to `timeout_ms` (at most 30 s) for the computer's notes to change
/// from `since` (empty: answers at once). Returns the new change token. A
/// changed token means: sync now.
#[uniffi::export]
pub fn peer_wait(remote: RemoteSettings, device: String, since: String, timeout_ms: u64) -> Result<String, SyncException> {
    let mut c: CoreRemote = remote.into();
    c.peer_device = device;
    let peer = setup::build_peer(&c).map_err(settings_err)?;
    Ok(peer.wait(&since, std::time::Duration::from_millis(timeout_ms))?)
}

/// Where notes go on the server when the folder isn't in an Obsidian vault.
#[uniffi::export]
pub fn standalone_place() -> Vec<String> {
    vec![setup::STANDALONE_VAULT.to_string(), setup::STANDALONE_PATH.to_string()]
}

#[cfg(test)]
mod peer_tests {
    use super::*;
    use vault_stickies_sync::peer::server::{Gate, Identity, PeerServer, ServerOptions};
    use vault_stickies_sync::remote::folder::FolderRemote;

    #[test]
    fn syncs_with_a_paired_computer() {
        let tmp = tempfile::tempdir().unwrap();
        let desk = tmp.path().join("desk");
        let phone = tmp.path().join("phone");
        std::fs::create_dir_all(&desk).unwrap();
        std::fs::create_dir_all(&phone).unwrap();
        std::fs::write(desk.join("Desk.md"), "desk").unwrap();
        let id = Identity::generate().unwrap();
        let gate: Arc<Gate> = Arc::new(|t: &str, _: &str| t == "tok");
        let srv = PeerServer::start(
            &id,
            Arc::new(FolderRemote::new(&desk, tmp.path().join("side"))),
            gate,
            ServerOptions { name: "Desk".into(), port: 0, advertise: false, public: false },
        )
        .unwrap();
        let addr = format!("127.0.0.1:{}", srv.port());
        let link = srv.pair_link("tok", Some(vec!["127.0.0.1:9".into(), addr.clone()])).to_link();

        let p = parse_pair_link(link).unwrap();
        assert_eq!(p.name, "Desk");
        let remote = RemoteSettings {
            backend: "peer".into(),
            peer_addrs: p.addrs.join(","),
            peer_fingerprint: p.fingerprint.clone(),
            peer_token: p.token.clone(),
            ..Default::default()
        };
        assert_eq!(peer_hello(remote.clone(), "Pixel".into()).unwrap(), "Desk");
        let opts = SyncOptions { vault_path: "ignored".into(), e2e_password: "ignored".into(), e2e_method: String::new(), device: "Pixel".into(), local_id: "p".into(), sibling_state_path: String::new() };
        let state = tmp.path().join("state.json").to_string_lossy().into_owned();
        let r = sync_dir(phone.to_string_lossy().into(), remote.clone(), opts.clone(), state.clone()).unwrap();
        assert_eq!(r.downloaded, vec!["Desk.md"]);
        assert_eq!(r.peer_addr.as_deref(), Some(addr.as_str()));
        assert!(!remote_has_changes(remote.clone(), opts.clone(), state.clone()).unwrap());

        let t = peer_wait(remote.clone(), "Pixel".into(), String::new(), 0).unwrap();
        std::fs::write(desk.join("Desk.md"), "edited").unwrap();
        assert_ne!(peer_wait(remote.clone(), "Pixel".into(), t, 5000).unwrap(), "");
        assert!(remote_has_changes(remote.clone(), opts.clone(), state.clone()).unwrap());

        // Unpaired (wrong token): a clear message.
        let bad = RemoteSettings { peer_token: "nope".into(), ..remote };
        match sync_dir(phone.to_string_lossy().into(), bad, opts, state) {
            Err(SyncException::Auth { msg }) => assert!(msg.contains("no longer paired"), "{msg}"),
            other => panic!("{other:?}"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeMap;
    use std::sync::Mutex;

    /// A folder kept in memory, standing in for Kotlin's SAF folder.
    #[derive(Default)]
    struct MemFolder {
        files: Mutex<BTreeMap<String, (Vec<u8>, i64)>>,
        trashed: Mutex<Vec<String>>,
        clock: Mutex<i64>,
    }

    impl NoteFolder for MemFolder {
        fn list(&self) -> Result<Vec<LocalFile>, SyncException> {
            Ok(self.files.lock().unwrap().iter().map(|(n, (d, t))| LocalFile { name: n.clone(), size: d.len() as u64, mtime: *t }).collect())
        }
        fn read(&self, name: String) -> Result<Vec<u8>, SyncException> {
            self.files.lock().unwrap().get(&name).map(|f| f.0.clone()).ok_or(SyncException::Failed { msg: "missing".into() })
        }
        fn write(&self, name: String, data: Vec<u8>) -> Result<LocalFile, SyncException> {
            let mut c = self.clock.lock().unwrap();
            *c += 1000;
            let f = LocalFile { name: name.clone(), size: data.len() as u64, mtime: *c };
            self.files.lock().unwrap().insert(name, (data, *c));
            Ok(f)
        }
        fn trash(&self, name: String) -> Result<(), SyncException> {
            self.files.lock().unwrap().remove(&name);
            self.trashed.lock().unwrap().push(name);
            Ok(())
        }
        fn stat(&self, name: String) -> Option<LocalFile> {
            self.files.lock().unwrap().get(&name).map(|(d, t)| LocalFile { name: name.clone(), size: d.len() as u64, mtime: *t })
        }
    }

    fn opts(device: &str) -> SyncOptions {
        SyncOptions { vault_path: "Sticky".into(), e2e_password: "pw".into(), e2e_method: String::new(), device: device.into(), local_id: device.into(), sibling_state_path: String::new() }
    }

    #[test]
    fn errors_are_sorted_for_the_ui() {
        assert!(matches!(SyncException::from(SyncError::Network("x".into())), SyncException::Offline { .. }));
        assert!(matches!(SyncException::from(SyncError::Http { status: 401, what: "x".into() }), SyncException::Auth { .. }));
        assert!(matches!(SyncException::from(SyncError::WrongPassword), SyncException::Auth { .. }));
        assert!(matches!(SyncException::from(SyncError::RemoteLooksEmpty(3)), SyncException::Settings { .. }));
        let bad = RemoteSettings { backend: "webdav".into(), webdav_url: "nope".into(), ..Default::default() };
        assert!(matches!(test_connection(bad, opts("A")), Err(SyncException::Settings { .. })));
    }

    #[test]
    fn imports_links() {
        let link = "obsidian://remotely-sync?func=settings&vault=V&data=%7B%22serviceType%22%3A%22webdav%22%2C%22webdav%22%3A%7B%22address%22%3A%22https%3A%2F%2Fh%2Fdav%22%2C%22username%22%3A%22u%22%2C%22password%22%3A%22p%22%7D%2C%22password%22%3A%22e%22%7D";
        let i = import_remotely_sync_link(link.into()).unwrap();
        assert_eq!(i.remote.webdav_url, "https://h/dav");
        assert_eq!(i.remote.webdav_dir, "V");
        assert_eq!(i.e2e_password.as_deref(), Some("e"));
        assert!(i.connection);
    }

    /// The foreign folder and a plain directory sync with each other through
    /// a live WebDAV server, when one is given (VS_WEBDAV_URL); see the
    /// sync-core README for running WsgiDAV.
    #[test]
    fn foreign_folder_and_dir_sync_through_webdav() {
        let Ok(url) = std::env::var("VS_WEBDAV_URL") else { return eprintln!("skipped: set VS_WEBDAV_URL") };
        let remote = RemoteSettings {
            backend: "webdav".into(),
            webdav_url: url,
            webdav_user: std::env::var("VS_WEBDAV_USER").unwrap_or_default(),
            webdav_password: std::env::var("VS_WEBDAV_PASS").unwrap_or_default(),
            webdav_dir: format!("ffi-test-{}", now_ms()),
            ..Default::default()
        };
        let tmp = tempfile::TempDir::new().unwrap();
        let dir = tmp.path().join("notes");
        std::fs::create_dir_all(&dir).unwrap();
        let st = |n: &str| tmp.path().join(n).to_string_lossy().into_owned();

        let phone = Arc::new(MemFolder::default());
        phone.write("Groceries.md".into(), b"- [ ] milk\n".to_vec()).unwrap();
        let r = sync_folder(phone.clone(), remote.clone(), opts("Phone"), st("phone.json")).unwrap();
        assert_eq!(r.uploaded, vec!["Groceries.md"]);
        assert!(test_connection(remote.clone(), opts("Phone")).unwrap().contains("1 note"));

        let r = sync_dir(dir.to_string_lossy().into(), remote.clone(), opts("Laptop"), st("laptop.json")).unwrap();
        assert_eq!(r.downloaded, vec!["Groceries.md"]);
        assert!(r.changed_local);
        assert_eq!(std::fs::read_to_string(dir.join("Groceries.md")).unwrap(), "- [ ] milk\n");

        // Delete on the laptop: the phone moves it to its trash.
        std::fs::remove_file(dir.join("Groceries.md")).unwrap();
        sync_dir(dir.to_string_lossy().into(), remote.clone(), opts("Laptop"), st("laptop.json")).unwrap();
        assert!(remote_has_changes(remote.clone(), opts("Phone"), st("phone.json")).unwrap());
        let r = sync_folder(phone.clone(), remote.clone(), opts("Phone"), st("phone.json")).unwrap();
        assert_eq!(r.trashed, vec!["Groceries.md"]);
        assert_eq!(*phone.trashed.lock().unwrap(), vec!["Groceries.md"]);
        assert!(r.summary.unwrap().contains("Moved to Trash"));
        assert!(!remote_has_changes(remote.clone(), opts("Phone"), st("phone.json")).unwrap());

        let wrong = SyncOptions { e2e_password: "nope".into(), ..opts("Tablet") };
        assert!(matches!(sync_folder(Arc::new(MemFolder::default()), remote, wrong, st("t.json")), Err(SyncException::Auth { .. })));
    }
}
