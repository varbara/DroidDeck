//! Headless Steam Cloud (`ICloudService`) sync for NoSteam launches: downloads newer Cloud saves
//! before launching and uploads modified/new local saves after exit, mirroring Goldberg's
//! `GSE Saves/<appid>/remote` with `Steam/userdata/<account32>/<appid>/remote`.

use crate::steam::depot_config::atomic_write_synced;
use crate::steam::http;
use crate::steam::vdf::KVNode;
use crate::steam::pb::ccloud::{
    CCloudAppFileInfo, CCloudBeginAppUploadBatchRequest, CCloudBeginAppUploadBatchResponse,
    CCloudClientBeginFileUploadRequest, CCloudClientBeginFileUploadResponse,
    CCloudClientCommitFileUploadRequest, CCloudClientCommitFileUploadResponse,
    CCloudClientDeleteFileRequest, CCloudClientFileDownloadRequest,
    CCloudClientFileDownloadResponse, CCloudCompleteAppUploadBatchRequest,
    CCloudGetAppFileChangelistRequest, CCloudGetAppFileChangelistResponse,
};
use crate::steam::session::Session;
use flate2::read::{DeflateDecoder, ZlibDecoder};
use serde_json::{json, Value};
use sha1::{Digest, Sha1};
use std::collections::{BTreeMap, HashSet};
use std::fs;
use std::io::Read;
use std::path::{Component, Path, PathBuf};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const CLOUD_TIMEOUT: Duration = Duration::from_secs(20);
const STATE_FILE: &str = "dd-cloud-state.json";
const MAX_SCAN_DEPTH: usize = 6;

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct SyncReport {
    pub downloaded: usize,
    pub uploaded: usize,
    pub deleted: usize,
    pub skipped: usize,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
struct TrackedFile {
    sha1: String,
    mtime: u64,
    size: u64,
}

#[derive(Clone, Debug, Default)]
struct CloudState {
    change_number: u64,
    files: BTreeMap<String, TrackedFile>,
}

fn sha1_bytes(data: &[u8]) -> Vec<u8> {
    let mut hasher = Sha1::new();
    hasher.update(data);
    hasher.finalize().to_vec()
}

fn hex_encode(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        use std::fmt::Write as _;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

fn file_mtime_secs(meta: &fs::Metadata) -> u64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn safe_relative_path(raw: &str) -> Option<PathBuf> {
    let normalized = raw.replace('\\', "/");
    let trimmed = normalized.trim_start_matches('/');
    if trimmed.is_empty() {
        return None;
    }
    let mut rel = PathBuf::new();
    for comp in Path::new(trimmed).components() {
        match comp {
            Component::Normal(part) => rel.push(part),
            Component::CurDir => {}
            _ => return None,
        }
    }
    (!rel.as_os_str().is_empty()).then_some(rel)
}

fn canonical_prefix(prefix: &str) -> String {
    let trimmed = prefix.trim().trim_end_matches(|c| c == '/' || c == '\\');
    match trimmed.to_ascii_lowercase().as_str() {
        "" | "steamuserdata" | "userdata" => String::new(),
        "winappdatalocal" | "%winappdatalocal%" => "WinAppDataLocal".to_string(),
        "winappdatalocallow" | "%winappdatalocallow%" => "WinAppDataLocalLow".to_string(),
        "winappdataroaming" | "%winappdataroaming%" => "WinAppDataRoaming".to_string(),
        "winmydocuments" | "%winmydocuments%" => "WinMyDocuments".to_string(),
        "winsavedgames" | "%winsavedgames%" => "WinSavedGames".to_string(),
        "gameinstall" | "%gameinstall%" => "GameInstall".to_string(),
        _ => trimmed.trim_matches('%').to_string(),
    }
}

fn cloud_key(prefix: &str, rel: &Path) -> String {
    let rel_str = rel.to_string_lossy().replace('\\', "/");
    let canon = canonical_prefix(prefix);
    if canon.is_empty() {
        rel_str
    } else {
        format!("{canon}/{rel_str}")
    }
}

fn prefix_base_dir(
    prefix: &str,
    userdata_remote: &Path,
    install_dir: &Path,
    compat_dir: &Path,
) -> Option<PathBuf> {
    let steamuser = compat_dir.join("pfx/drive_c/users/steamuser");
    let p = prefix
        .trim()
        .trim_end_matches(|c| c == '/' || c == '\\')
        .to_ascii_lowercase();
    match p.as_str() {
        "" | "steamuserdata" | "userdata" => Some(userdata_remote.to_path_buf()),
        "%winappdatalocal%" | "winappdatalocal" => Some(steamuser.join("AppData/Local")),
        "%winappdatalocallow%" | "winappdatalocallow" => Some(steamuser.join("AppData/LocalLow")),
        "%winappdataroaming%" | "winappdataroaming" => Some(steamuser.join("AppData/Roaming")),
        "%winmydocuments%" | "winmydocuments" => Some(steamuser.join("Documents")),
        "%winsavedgames%" | "winsavedgames" => Some(steamuser.join("Saved Games")),
        "%gameinstall%" | "gameinstall" => {
            (!install_dir.as_os_str().is_empty()).then(|| install_dir.to_path_buf())
        }
        _ => None,
    }
}

fn load_state(compat_dir: &Path) -> CloudState {
    let path = compat_dir.join(STATE_FILE);
    let Ok(text) = fs::read_to_string(path) else {
        return CloudState::default();
    };
    let Ok(val) = serde_json::from_str::<Value>(&text) else {
        return CloudState::default();
    };
    let change_number = val.get("change_number").and_then(Value::as_u64).unwrap_or(0);
    let mut files = BTreeMap::new();
    if let Some(map) = val.get("files").and_then(Value::as_object) {
        for (k, v) in map {
            let Some(sha1) = v.get("sha1").and_then(Value::as_str) else {
                continue;
            };
            files.insert(
                k.clone(),
                TrackedFile {
                    sha1: sha1.to_string(),
                    mtime: v.get("mtime").and_then(Value::as_u64).unwrap_or(0),
                    size: v.get("size").and_then(Value::as_u64).unwrap_or(0),
                },
            );
        }
    }
    CloudState {
        change_number,
        files,
    }
}

fn save_state(compat_dir: &Path, state: &CloudState) {
    let files_obj: serde_json::Map<String, Value> = state
        .files
        .iter()
        .map(|(k, v)| {
            (
                k.clone(),
                json!({"sha1": v.sha1, "mtime": v.mtime, "size": v.size}),
            )
        })
        .collect();
    let payload = json!({
        "change_number": state.change_number,
        "files": files_obj,
    });
    let _ = atomic_write_synced(&compat_dir.join(STATE_FILE), payload.to_string().as_bytes());
}

fn decompress_cloud_payload(raw: &[u8], expected_raw_size: u32) -> Result<Vec<u8>, String> {
    if raw.len() == expected_raw_size as usize {
        return Ok(raw.to_vec());
    }
    // Steam UFS serves single-file ZIP archives (PK\x03\x04) when compressed.
    if raw.len() >= 30 && &raw[..4] == b"PK\x03\x04" {
        let method = u16::from_le_bytes([raw[8], raw[9]]);
        let comp_size = u32::from_le_bytes([raw[18], raw[19], raw[20], raw[21]]) as usize;
        let name_len = u16::from_le_bytes([raw[26], raw[27]]) as usize;
        let extra_len = u16::from_le_bytes([raw[28], raw[29]]) as usize;
        let data_start = 30 + name_len + extra_len;
        let data_end = data_start.saturating_add(comp_size);
        if data_end <= raw.len() {
            let slice = &raw[data_start..data_end];
            if method == 0 {
                return Ok(slice.to_vec());
            }
            if method == 8 {
                let mut out = Vec::with_capacity(expected_raw_size as usize);
                DeflateDecoder::new(slice)
                    .read_to_end(&mut out)
                    .map_err(|err| format!("zip deflate: {err}"))?;
                return Ok(out);
            }
        }
    }
    if raw.starts_with(&[0x78]) {
        let mut out = Vec::with_capacity(expected_raw_size as usize);
        if ZlibDecoder::new(raw).read_to_end(&mut out).is_ok() && out.len() == expected_raw_size as usize {
            return Ok(out);
        }
    }
    Ok(raw.to_vec())
}

fn mirror_dirs(src_dir: &Path, dst_dir: &Path, tracked_remote_keys: Option<&HashSet<String>>) {
    if !src_dir.is_dir() {
        return;
    }
    let mut stack = vec![src_dir.to_path_buf()];
    let mut seen_rel = HashSet::new();
    while let Some(dir) = stack.pop() {
        let Ok(entries) = fs::read_dir(&dir) else {
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            let Ok(ft) = entry.file_type() else {
                continue;
            };
            if ft.is_dir() {
                stack.push(path);
                continue;
            }
            if !ft.is_file() {
                continue;
            }
            let Ok(rel) = path.strip_prefix(src_dir) else {
                continue;
            };
            let rel_key = rel.to_string_lossy().replace('\\', "/");
            seen_rel.insert(rel_key);
            let target = dst_dir.join(rel);
            let src_mtime = fs::metadata(&path).map(|m| file_mtime_secs(&m)).unwrap_or(0);
            let dst_mtime = fs::metadata(&target).map(|m| file_mtime_secs(&m)).unwrap_or(0);
            if !target.is_file() || src_mtime > dst_mtime {
                if let Ok(bytes) = fs::read(&path) {
                    let _ = atomic_write_synced(&target, &bytes);
                }
            }
        }
    }
    if let Some(tracked) = tracked_remote_keys {
        for key in tracked {
            if !seen_rel.contains(key) {
                if let Some(rel) = safe_relative_path(key) {
                    let _ = fs::remove_file(dst_dir.join(rel));
                }
            }
        }
    }
}

fn collect_files_recursive(base: &Path, current: &Path, depth: usize, out: &mut Vec<PathBuf>) {
    if depth > MAX_SCAN_DEPTH {
        return;
    }
    let Ok(entries) = fs::read_dir(current) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_dir() {
            collect_files_recursive(base, &path, depth + 1, out);
        } else if ft.is_file() && path.strip_prefix(base).is_ok() {
            out.push(path);
        }
    }
}

fn ufs_savefile_roots(app_info: Option<&KVNode>) -> Vec<(String, String)> {
    let mut specs = Vec::new();
    let Some(ufs) = app_info.and_then(|root| root.child("ufs")) else {
        return specs;
    };
    let Some(savefiles) = ufs.child("savefiles") else {
        return specs;
    };
    for entry in &savefiles.children {
        if let Some(platforms) = entry.child("platforms") {
            let has_windows = platforms.children.iter().any(|p| {
                let v = p.as_string("");
                v.eq_ignore_ascii_case("windows") || v.eq_ignore_ascii_case("all")
            });
            if !platforms.children.is_empty() && !has_windows {
                continue;
            }
        }
        let root = entry
            .child("root")
            .map(|n| n.as_string(""))
            .unwrap_or_default();
        let path = entry
            .child("path")
            .map(|n| n.as_string(""))
            .unwrap_or_default();
        specs.push((root, path));
    }
    specs
}

fn fetch_changelist(session: &Session, app_id: u32) -> Result<CCloudGetAppFileChangelistResponse, String> {
    let req = CCloudGetAppFileChangelistRequest {
        appid: app_id,
        synced_change_number: 0,
    }
    .serialize();
    let (eresult, body) = session
        .service_call("Cloud.GetAppFileChangelist#1", req)
        .ok_or_else(|| "cloud_changelist: no response".to_string())?;
    if eresult != 1 {
        return Err(format!("cloud_changelist: eresult {eresult}"));
    }
    CCloudGetAppFileChangelistResponse::deserialize(&body)
        .ok_or_else(|| "cloud_changelist: malformed protobuf".to_string())
}

fn download_cloud_file(
    session: &Session,
    app_id: u32,
    file: &CCloudAppFileInfo,
    dest: &Path,
) -> Result<(), String> {
    let req = CCloudClientFileDownloadRequest {
        appid: app_id,
        file_name: file.file_name.clone(),
        realm: 1,
    }
    .serialize();
    let (eresult, body) = session
        .service_call("Cloud.ClientFileDownload#1", req)
        .ok_or_else(|| "cloud_download: no response".to_string())?;
    if eresult != 1 {
        return Err(format!("cloud_download: eresult {eresult}"));
    }
    let resp = CCloudClientFileDownloadResponse::deserialize(&body)
        .ok_or_else(|| "cloud_download: malformed protobuf".to_string())?;
    if resp.explicit_delete || resp.url_host.is_empty() {
        return Ok(());
    }
    let scheme = if resp.use_https { "https" } else { "http" };
    let url = format!("{scheme}://{}{}", resp.url_host, resp.url_path);
    let headers: Vec<(String, String)> = resp
        .request_headers
        .into_iter()
        .map(|h| (h.name, h.value))
        .collect();
    let http_resp = http::request_with_headers(
        "GET",
        &url,
        &headers,
        None,
        CLOUD_TIMEOUT,
        &session.ca_bundle_path,
    )?;
    if http_resp.status < 200 || http_resp.status >= 300 {
        return Err(format!("cloud_download: HTTP {}", http_resp.status));
    }
    let payload = decompress_cloud_payload(&http_resp.body, resp.raw_file_size)?;
    if !resp.sha_file.is_empty() && sha1_bytes(&payload) != resp.sha_file {
        return Err("cloud_download: sha1 mismatch".to_string());
    }
    if !atomic_write_synced(dest, &payload) {
        return Err("cloud_download: write failed".to_string());
    }
    Ok(())
}

fn upload_cloud_file(
    session: &Session,
    app_id: u32,
    cloud_name: &str,
    data: &[u8],
    mtime: u64,
    batch_id: u64,
) -> Result<Vec<u8>, String> {
    let sha = sha1_bytes(data);
    let len = u32::try_from(data.len()).map_err(|_| "cloud_upload: file too large".to_string())?;
    let begin_req = CCloudClientBeginFileUploadRequest {
        appid: app_id,
        file_size: len,
        raw_file_size: len,
        file_sha: sha.clone(),
        time_stamp: if mtime > 0 { mtime } else { now_secs() },
        filename: cloud_name.to_string(),
        platforms_to_sync: u32::MAX,
        cell_id: session.cell_id(),
        can_encrypt: false,
        is_shared_file: false,
        upload_batch_id: batch_id,
    }
    .serialize();
    let (eresult, body) = session
        .service_call("Cloud.ClientBeginFileUpload#1", begin_req)
        .ok_or_else(|| "cloud_upload_begin: no response".to_string())?;
    if eresult != 1 {
        return Err(format!("cloud_upload_begin: eresult {eresult}"));
    }
    let begin = CCloudClientBeginFileUploadResponse::deserialize(&body)
        .ok_or_else(|| "cloud_upload_begin: malformed protobuf".to_string())?;
    if begin.block_requests.is_empty() {
        return Ok(sha);
    }
    for block in begin.block_requests {
        let body = if !block.explicit_body_data.is_empty() {
            block.explicit_body_data
        } else {
            let start = block.block_offset as usize;
            let end = start.saturating_add(block.block_length as usize);
            if end > data.len() {
                return Err("cloud_upload: invalid block range".to_string());
            }
            data[start..end].to_vec()
        };
        let scheme = if block.use_https { "https" } else { "http" };
        let url = format!("{scheme}://{}{}", block.url_host, block.url_path);
        let method = match block.http_method {
            3 => "POST",
            4 | 0 => "PUT",
            _ => "PUT",
        };
        let headers: Vec<(String, String)> = block
            .request_headers
            .into_iter()
            .map(|h| (h.name, h.value))
            .collect();
        let resp = http::request_with_headers(
            method,
            &url,
            &headers,
            Some(body),
            CLOUD_TIMEOUT,
            &session.ca_bundle_path,
        )?;
        if resp.status < 200 || resp.status >= 300 {
            return Err(format!("cloud_upload: HTTP {}", resp.status));
        }
    }
    let commit_req = CCloudClientCommitFileUploadRequest {
        transfer_succeeded: true,
        appid: app_id,
        file_sha: sha.clone(),
        filename: cloud_name.to_string(),
    }
    .serialize();
    let (commit_res, commit_body) = session
        .service_call("Cloud.ClientCommitFileUpload#1", commit_req)
        .ok_or_else(|| "cloud_upload_commit: no response".to_string())?;
    if commit_res != 1 {
        return Err(format!("cloud_upload_commit: eresult {commit_res}"));
    }
    let commit = CCloudClientCommitFileUploadResponse::deserialize(&commit_body)
        .ok_or_else(|| "cloud_upload_commit: malformed protobuf".to_string())?;
    if !commit.file_committed {
        return Err("cloud_upload_commit: not committed".to_string());
    }
    Ok(sha)
}

fn complete_upload_batch(
    session: &Session,
    app_id: u32,
    batch_id: u64,
    batch_eresult: u32,
) -> Result<(), String> {
    let req = CCloudCompleteAppUploadBatchRequest {
        appid: app_id,
        batch_id,
        batch_eresult,
    }
    .serialize();
    let (eresult, _) = session
        .service_call("Cloud.CompleteAppUploadBatchBlocking#1", req)
        .ok_or_else(|| "cloud_upload_batch_complete: no response".to_string())?;
    if eresult != 1 {
        return Err(format!("cloud_upload_batch_complete: eresult {eresult}"));
    }
    Ok(())
}

pub fn sync_app(
    session: &Session,
    app_id: u32,
    direction: &str,
    steam_root: &Path,
    install_dir: &Path,
    compat_dir: &Path,
) -> Result<SyncReport, String> {
    if app_id == 0 || compat_dir.as_os_str().is_empty() {
        return Err("bad arguments".to_string());
    }
    let account_id32 = (session.steam_id & 0xFFFF_FFFF) as u32;
    let userdata_remote = steam_root
        .join("userdata")
        .join(account_id32.to_string())
        .join(app_id.to_string())
        .join("remote");
    let gse_remote = compat_dir
        .join("pfx/drive_c/users/steamuser/AppData/Roaming/GSE Saves")
        .join(app_id.to_string())
        .join("remote");
    let _ = fs::create_dir_all(&userdata_remote);
    let _ = fs::create_dir_all(compat_dir);

    let mut state = load_state(compat_dir);
    let changelist = fetch_changelist(session, app_id)?;
    state.change_number = changelist.current_change_number;
    let mut report = SyncReport::default();

    if direction == "down" {
        for file in &changelist.files {
            if file.persist_state != 0 {
                continue;
            }
            let prefix = changelist
                .path_prefixes
                .get(file.path_prefix_index as usize)
                .map(String::as_str)
                .unwrap_or("");
            let Some(base) = prefix_base_dir(prefix, &userdata_remote, install_dir, compat_dir) else {
                report.skipped += 1;
                continue;
            };
            let Some(rel) = safe_relative_path(&file.file_name) else {
                report.skipped += 1;
                continue;
            };
            let dest = base.join(&rel);
            let key = cloud_key(prefix, &rel);
            let cloud_sha = hex_encode(&file.sha_file);
            let should_download = match fs::read(&dest) {
                Err(_) => true,
                Ok(local_bytes) => {
                    let local_sha = hex_encode(&sha1_bytes(&local_bytes));
                    if local_sha == cloud_sha {
                        false
                    } else if let Some(prev) = state.files.get(&key) {
                        local_sha == prev.sha1
                    } else {
                        let local_mtime = fs::metadata(&dest).map(|m| file_mtime_secs(&m)).unwrap_or(0);
                        file.time_stamp > local_mtime
                    }
                }
            };
            if should_download {
                download_cloud_file(session, app_id, file, &dest)?;
                report.downloaded += 1;
            }
            let mtime = fs::metadata(&dest).map(|m| file_mtime_secs(&m)).unwrap_or(file.time_stamp);
            state.files.insert(
                key,
                TrackedFile {
                    sha1: cloud_sha,
                    mtime,
                    size: file.raw_file_size as u64,
                },
            );
        }
        if gse_remote.parent().is_some_and(Path::exists) || userdata_remote.is_dir() {
            mirror_dirs(&userdata_remote, &gse_remote, None);
        }
        save_state(compat_dir, &state);
        return Ok(report);
    }

    if direction == "up" {
        let tracked_remote: HashSet<String> = state
            .files
            .keys()
            .filter(|k| !k.starts_with('%'))
            .cloned()
            .collect();
        if gse_remote.is_dir() {
            mirror_dirs(&gse_remote, &userdata_remote, Some(&tracked_remote));
        }

        let mut cloud_map: BTreeMap<String, (String, Vec<u8>, u64)> = BTreeMap::new();
        for file in &changelist.files {
            if file.persist_state != 0 {
                continue;
            }
            let prefix = changelist
                .path_prefixes
                .get(file.path_prefix_index as usize)
                .map(String::as_str)
                .unwrap_or("");
            if let Some(rel) = safe_relative_path(&file.file_name) {
                cloud_map.insert(
                    cloud_key(prefix, &rel),
                    (hex_encode(&file.sha_file), file.sha_file.clone(), file.time_stamp),
                );
            }
        }
        let cloud_lookup: BTreeMap<String, (String, Vec<u8>, u64)> = cloud_map
            .iter()
            .map(|(key, (_sha_hex, sha_bytes, time_stamp))| {
                (
                    key.to_ascii_lowercase(),
                    (key.clone(), sha_bytes.clone(), *time_stamp),
                )
            })
            .collect();

        let mut local_candidates: BTreeMap<String, PathBuf> = BTreeMap::new();
        let mut remote_files = Vec::new();
        collect_files_recursive(&userdata_remote, &userdata_remote, 0, &mut remote_files);
        for path in remote_files {
            if let Ok(rel) = path.strip_prefix(&userdata_remote) {
                local_candidates.insert(cloud_key("", rel), path);
            }
        }
        let app_info = session.app_info(app_id);
        for (root_name, sub_path) in ufs_savefile_roots(app_info.as_ref()) {
            let Some(base) = prefix_base_dir(&root_name, &userdata_remote, install_dir, compat_dir) else {
                continue;
            };
            let scan_root = safe_relative_path(&sub_path).map(|p| base.join(p)).unwrap_or(base.clone());
            let mut found = Vec::new();
            collect_files_recursive(&base, &scan_root, 0, &mut found);
            for path in found {
                if let Ok(rel) = path.strip_prefix(&base) {
                    local_candidates.insert(cloud_key(&root_name, rel), path);
                }
            }
        }
        // Also re-check any previously synced prefixed files.
        for key in state.files.keys() {
            if let Some((prefix, rest)) = key.split_once('/') {
                if prefix.starts_with('%') {
                    if let (Some(base), Some(rel)) = (
                        prefix_base_dir(prefix, &userdata_remote, install_dir, compat_dir),
                        safe_relative_path(rest),
                    ) {
                        let p = base.join(rel);
                        if p.is_file() {
                            local_candidates.insert(key.clone(), p);
                        }
                    }
                }
            }
        }

        let mut to_upload: Vec<(String, PathBuf, Vec<u8>, u64)> = Vec::new();
        for (key, path) in &local_candidates {
            let Ok(bytes) = fs::read(path) else {
                continue;
            };
            let local_sha_bytes = sha1_bytes(&bytes);
            let local_mtime = fs::metadata(path).map(|m| file_mtime_secs(&m)).unwrap_or(0);
            let matched = cloud_lookup.get(&key.to_ascii_lowercase());
            let needs_upload = match matched {
                None => true,
                Some((_, cloud_sha_bytes, _)) => cloud_sha_bytes != &local_sha_bytes,
            };
            if needs_upload {
                let cloud_name = matched
                    .map(|(exact, ..)| exact.clone())
                    .unwrap_or_else(|| key.clone());
                to_upload.push((cloud_name, path.clone(), bytes, local_mtime));
            }
        }

        let prev_keys: Vec<String> = state.files.keys().cloned().collect();
        let mut to_delete: Vec<String> = Vec::new();
        for key in &prev_keys {
            if local_candidates.contains_key(key) {
                continue;
            }
            if let Some((exact, ..)) = cloud_lookup.get(&key.to_ascii_lowercase()) {
                if !to_delete.iter().any(|k| k.eq_ignore_ascii_case(exact)) {
                    to_delete.push(exact.clone());
                }
            }
        }

        if !to_upload.is_empty() || !to_delete.is_empty() {
            let begin_req = CCloudBeginAppUploadBatchRequest {
                appid: app_id,
                machine_name: "DroidDeck".to_string(),
                files_to_upload: to_upload.iter().map(|(name, ..)| name.clone()).collect(),
                files_to_delete: to_delete.clone(),
                client_id: session.steam_id,
                app_build_id: 0,
            }
            .serialize();
            let (eresult, body) = session
                .service_call("Cloud.BeginAppUploadBatch#1", begin_req)
                .ok_or_else(|| "cloud_upload_batch_begin: no response".to_string())?;
            if eresult != 1 {
                return Err(format!("cloud_upload_batch_begin: eresult {eresult}"));
            }
            let batch = CCloudBeginAppUploadBatchResponse::deserialize(&body)
                .ok_or_else(|| "cloud_upload_batch_begin: malformed protobuf".to_string())?;
            let batch_id = batch.batch_id;

            let batch_result: Result<(), String> = (|| {
                for (cloud_name, local_path, data, mtime) in &to_upload {
                    let uploaded_sha =
                        upload_cloud_file(session, app_id, cloud_name, data, *mtime, batch_id)?;
                    let key = local_candidates
                        .iter()
                        .find(|(_, p)| p.as_path() == local_path.as_path())
                        .map(|(k, _)| k.clone())
                        .ok_or_else(|| "cloud_upload: missing state key".to_string())?;
                    state.files.insert(
                        key,
                        TrackedFile {
                            sha1: hex_encode(&uploaded_sha),
                            mtime: *mtime,
                            size: data.len() as u64,
                        },
                    );
                    report.uploaded += 1;
                }
                for cloud_name in &to_delete {
                    let req = CCloudClientDeleteFileRequest {
                        appid: app_id,
                        filename: cloud_name.clone(),
                    }
                    .serialize();
                    let (eresult, _) = session
                        .service_call("Cloud.ClientDeleteFile#1", req)
                        .ok_or_else(|| "cloud_delete: no response".to_string())?;
                    if eresult != 1 {
                        return Err(format!("cloud_delete: eresult {eresult}"));
                    }
                    report.deleted += 1;
                }
                Ok(())
            })();

            let batch_eresult = if batch_result.is_ok() { 1 } else { 2 };
            let complete_result = complete_upload_batch(session, app_id, batch_id, batch_eresult);
            batch_result?;
            complete_result?;

            if batch.app_change_number > state.change_number {
                state.change_number = batch.app_change_number;
            }
        }

        for key in &prev_keys {
            if !local_candidates.contains_key(key) {
                state.files.remove(key);
            }
        }

        save_state(compat_dir, &state);
        return Ok(report);
    }

    Err(format!("unsupported direction: {direction}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_prefixes_and_rejects_traversal() {
        let userdata = Path::new("/steam/userdata/1/42/remote");
        let install = Path::new("/steam/common/Game");
        let compat = Path::new("/steam/compatdata/42");
        assert_eq!(
            prefix_base_dir("", userdata, install, compat),
            Some(userdata.to_path_buf())
        );
        assert_eq!(
            prefix_base_dir("%WinMyDocuments%", userdata, install, compat),
            Some(compat.join("pfx/drive_c/users/steamuser/Documents"))
        );
        assert!(safe_relative_path("../secret").is_none());
        assert_eq!(
            safe_relative_path("saves\\slot1.dat"),
            Some(PathBuf::from("saves/slot1.dat"))
        );
    }

    #[test]
    fn canonicalizes_autocloud_prefix_keys() {
        assert_eq!(
            cloud_key("WinAppDataLocalLow", Path::new("SquareEnix\\RomancingSaGa2\\save.dat")),
            "WinAppDataLocalLow/SquareEnix/RomancingSaGa2/save.dat"
        );
        assert_eq!(
            cloud_key("%WinAppDataLocalLow%/", Path::new("SquareEnix/RomancingSaGa2/save.dat")),
            "WinAppDataLocalLow/SquareEnix/RomancingSaGa2/save.dat"
        );
    }

    #[test]
    fn prefix_base_dir_trims_trailing_slashes() {
        let userdata = Path::new("/steam/userdata/1/42/remote");
        let install = Path::new("/steam/common/Game");
        let compat = Path::new("/steam/compatdata/42");
        assert_eq!(
            prefix_base_dir("%WinAppDataLocalLow%/", userdata, install, compat),
            Some(compat.join("pfx/drive_c/users/steamuser/AppData/LocalLow"))
        );
    }

    #[test]
    fn mirrors_gse_saves_and_tracks_state() {
        let base = std::env::temp_dir().join(format!("dd-cloud-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        let userdata = base.join("userdata/remote");
        let gse = base.join("gse/remote");
        fs::create_dir_all(&userdata).unwrap();
        fs::write(userdata.join("save.bin"), b"from-cloud").unwrap();
        mirror_dirs(&userdata, &gse, None);
        assert_eq!(fs::read(gse.join("save.bin")).unwrap(), b"from-cloud");

        let mut state = CloudState::default();
        state.change_number = 7;
        state.files.insert(
            "save.bin".to_string(),
            TrackedFile {
                sha1: hex_encode(&sha1_bytes(b"from-cloud")),
                mtime: 100,
                size: 10,
            },
        );
        save_state(&base, &state);
        let loaded = load_state(&base);
        assert_eq!(loaded.change_number, 7);
        assert_eq!(loaded.files["save.bin"].size, 10);
        let _ = fs::remove_dir_all(&base);
    }
}
