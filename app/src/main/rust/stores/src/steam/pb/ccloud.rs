use crate::steam::proto_wire::{Reader, Writer};

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct CCloudGetAppFileChangelistRequest {
    pub appid: u32,
    pub synced_change_number: u64,
}

impl CCloudGetAppFileChangelistRequest {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.uint32_field(1, self.appid);
        w.uint64_field(2, self.synced_change_number);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.appid = reader.u32()?,
                2 => msg.synced_change_number = reader.u64()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudAppFileInfo {
    pub file_name: String,
    pub sha_file: Vec<u8>,
    pub time_stamp: u64,
    pub raw_file_size: u32,
    pub persist_state: u32,
    pub platforms_to_sync: u32,
    pub path_prefix_index: u32,
    pub machine_name_index: u32,
}

impl CCloudAppFileInfo {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.string_field(1, &self.file_name);
        w.bytes_field(2, &self.sha_file);
        w.uint64_field(3, self.time_stamp);
        w.uint32_field(4, self.raw_file_size);
        w.uint32_field(5, self.persist_state);
        w.uint32_field(6, self.platforms_to_sync);
        w.uint32_field(7, self.path_prefix_index);
        w.uint32_field(8, self.machine_name_index);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.file_name = reader.string()?,
                2 => msg.sha_file = reader.bytes()?.to_vec(),
                3 => msg.time_stamp = reader.u64()?,
                4 => msg.raw_file_size = reader.u32()?,
                5 => msg.persist_state = reader.u32()?,
                6 => msg.platforms_to_sync = reader.u32()?,
                7 => msg.path_prefix_index = reader.u32()?,
                8 => msg.machine_name_index = reader.u32()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudGetAppFileChangelistResponse {
    pub current_change_number: u64,
    pub files: Vec<CCloudAppFileInfo>,
    pub is_only_delta: bool,
    pub path_prefixes: Vec<String>,
    pub machine_names: Vec<String>,
    pub app_buildid_hwm: u64,
}

impl CCloudGetAppFileChangelistResponse {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.uint64_field(1, self.current_change_number);
        for file in &self.files {
            w.submessage_field(2, &file.serialize());
        }
        w.bool_field(3, self.is_only_delta);
        for prefix in &self.path_prefixes {
            w.string_field(4, prefix);
        }
        for name in &self.machine_names {
            w.string_field(5, name);
        }
        w.uint64_field(6, self.app_buildid_hwm);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.current_change_number = reader.u64()?,
                2 => msg
                    .files
                    .push(CCloudAppFileInfo::deserialize(reader.bytes()?)?),
                3 => msg.is_only_delta = reader.boolean()?,
                4 => msg.path_prefixes.push(reader.string()?),
                5 => msg.machine_names.push(reader.string()?),
                6 => msg.app_buildid_hwm = reader.u64()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudClientFileDownloadRequest {
    pub appid: u32,
    pub file_name: String,
    pub realm: u32,
}

impl CCloudClientFileDownloadRequest {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.uint32_field(1, self.appid);
        w.string_field(2, &self.file_name);
        w.uint32_field(3, self.realm);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.appid = reader.u32()?,
                2 => msg.file_name = reader.string()?,
                3 => msg.realm = reader.u32()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudHttpHeader {
    pub name: String,
    pub value: String,
}

impl CCloudHttpHeader {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.string_field(1, &self.name);
        w.string_field(2, &self.value);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.name = reader.string()?,
                2 => msg.value = reader.string()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudClientFileDownloadResponse {
    pub appid: u32,
    pub file_size: u32,
    pub raw_file_size: u32,
    pub sha_file: Vec<u8>,
    pub time_stamp: u64,
    pub encrypted: bool,
    pub file_type: i32,
    pub use_https: bool,
    pub url_host: String,
    pub url_path: String,
    pub request_headers: Vec<CCloudHttpHeader>,
    pub explicit_delete: bool,
}

impl CCloudClientFileDownloadResponse {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.uint32_field(1, self.appid);
        w.uint32_field(2, self.file_size);
        w.uint32_field(3, self.raw_file_size);
        w.bytes_field(4, &self.sha_file);
        w.uint64_field(5, self.time_stamp);
        w.bool_field(6, self.encrypted);
        w.int32_field(7, self.file_type);
        w.bool_field(8, self.use_https);
        w.string_field(9, &self.url_host);
        w.string_field(10, &self.url_path);
        for header in &self.request_headers {
            w.submessage_field(11, &header.serialize());
        }
        w.bool_field(12, self.explicit_delete);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.appid = reader.u32()?,
                2 => msg.file_size = reader.u32()?,
                3 => msg.raw_file_size = reader.u32()?,
                4 => msg.sha_file = reader.bytes()?.to_vec(),
                5 => msg.time_stamp = reader.u64()?,
                6 => msg.encrypted = reader.boolean()?,
                7 => msg.file_type = reader.i32()?,
                8 => msg.use_https = reader.boolean()?,
                9 => msg.url_host = reader.string()?,
                10 => msg.url_path = reader.string()?,
                11 => msg
                    .request_headers
                    .push(CCloudHttpHeader::deserialize(reader.bytes()?)?),
                12 => msg.explicit_delete = reader.boolean()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudClientBeginFileUploadRequest {
    pub appid: u32,
    pub file_size: u32,
    pub raw_file_size: u32,
    pub file_sha: Vec<u8>,
    pub time_stamp: u64,
    pub filename: String,
    pub platforms_to_sync: u32,
    pub cell_id: u32,
    pub can_encrypt: bool,
    pub is_shared_file: bool,
    pub upload_batch_id: u64,
}

impl CCloudClientBeginFileUploadRequest {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.uint32_field(1, self.appid);
        w.uint32_field(2, self.file_size);
        w.uint32_field(3, self.raw_file_size);
        w.bytes_field(4, &self.file_sha);
        w.uint64_field(5, self.time_stamp);
        w.string_field(6, &self.filename);
        w.uint32_field(7, self.platforms_to_sync);
        w.uint32_field(9, self.cell_id);
        w.bool_field(10, self.can_encrypt);
        w.bool_field(11, self.is_shared_file);
        w.uint64_field(13, self.upload_batch_id);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.appid = reader.u32()?,
                2 => msg.file_size = reader.u32()?,
                3 => msg.raw_file_size = reader.u32()?,
                4 => msg.file_sha = reader.bytes()?.to_vec(),
                5 => msg.time_stamp = reader.u64()?,
                6 => msg.filename = reader.string()?,
                7 => msg.platforms_to_sync = reader.u32()?,
                9 => msg.cell_id = reader.u32()?,
                10 => msg.can_encrypt = reader.boolean()?,
                11 => msg.is_shared_file = reader.boolean()?,
                13 => msg.upload_batch_id = reader.u64()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudUploadBlockRequest {
    pub url_host: String,
    pub url_path: String,
    pub use_https: bool,
    pub http_method: u32,
    pub request_headers: Vec<CCloudHttpHeader>,
    pub block_offset: u64,
    pub block_length: u32,
    pub explicit_body_data: Vec<u8>,
    pub may_parallelize: bool,
}

impl CCloudUploadBlockRequest {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.string_field(1, &self.url_host);
        w.string_field(2, &self.url_path);
        w.bool_field(3, self.use_https);
        w.uint32_field(4, self.http_method);
        for header in &self.request_headers {
            w.submessage_field(5, &header.serialize());
        }
        w.uint64_field(6, self.block_offset);
        w.uint32_field(7, self.block_length);
        w.bytes_field(8, &self.explicit_body_data);
        w.bool_field(9, self.may_parallelize);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.url_host = reader.string()?,
                2 => msg.url_path = reader.string()?,
                3 => msg.use_https = reader.boolean()?,
                4 => msg.http_method = reader.u32()?,
                5 => msg
                    .request_headers
                    .push(CCloudHttpHeader::deserialize(reader.bytes()?)?),
                6 => msg.block_offset = reader.u64()?,
                7 => msg.block_length = reader.u32()?,
                8 => msg.explicit_body_data = reader.bytes()?.to_vec(),
                9 => msg.may_parallelize = reader.boolean()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudClientBeginFileUploadResponse {
    pub encrypt_file: bool,
    pub block_requests: Vec<CCloudUploadBlockRequest>,
}

impl CCloudClientBeginFileUploadResponse {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.bool_field(1, self.encrypt_file);
        for block in &self.block_requests {
            w.submessage_field(2, &block.serialize());
        }
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.encrypt_file = reader.boolean()?,
                2 => msg
                    .block_requests
                    .push(CCloudUploadBlockRequest::deserialize(reader.bytes()?)?),
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudClientCommitFileUploadRequest {
    pub transfer_succeeded: bool,
    pub appid: u32,
    pub file_sha: Vec<u8>,
    pub filename: String,
}

impl CCloudClientCommitFileUploadRequest {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.bool_field(1, self.transfer_succeeded);
        w.uint32_field(2, self.appid);
        w.bytes_field(3, &self.file_sha);
        w.string_field(4, &self.filename);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.transfer_succeeded = reader.boolean()?,
                2 => msg.appid = reader.u32()?,
                3 => msg.file_sha = reader.bytes()?.to_vec(),
                4 => msg.filename = reader.string()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct CCloudClientCommitFileUploadResponse {
    pub file_committed: bool,
}

impl CCloudClientCommitFileUploadResponse {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.bool_field(1, self.file_committed);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.file_committed = reader.boolean()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CCloudClientDeleteFileRequest {
    pub appid: u32,
    pub filename: String,
}

impl CCloudClientDeleteFileRequest {
    pub fn serialize(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut w = Writer::new(&mut out);
        w.uint32_field(1, self.appid);
        w.string_field(2, &self.filename);
        out
    }

    pub fn deserialize(body: &[u8]) -> Option<Self> {
        let mut reader = Reader::new(body);
        let mut msg = Self::default();
        while !reader.eof() {
            let Some(tag) = reader.next_tag() else {
                return reader.ok().then_some(msg);
            };
            match tag.field_number {
                1 => msg.appid = reader.u32()?,
                2 => msg.filename = reader.string()?,
                _ => {
                    if !reader.skip(tag.wire_type) {
                        return None;
                    }
                }
            }
        }
        Some(msg)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn changelist_request_roundtrips() {
        let request = CCloudGetAppFileChangelistRequest {
            appid: 480,
            synced_change_number: 12345,
        };
        let parsed = CCloudGetAppFileChangelistRequest::deserialize(&request.serialize()).unwrap();
        assert_eq!(parsed, request);
    }

    #[test]
    fn changelist_response_roundtrips_files_and_prefixes() {
        let response = CCloudGetAppFileChangelistResponse {
            current_change_number: 900,
            files: vec![CCloudAppFileInfo {
                file_name: "remote/settings.vdf".to_string(),
                sha_file: vec![1, 2, 3],
                time_stamp: 1700000000,
                raw_file_size: 64,
                persist_state: 2,
                platforms_to_sync: 3,
                path_prefix_index: 1,
                machine_name_index: 4,
            }],
            is_only_delta: true,
            path_prefixes: vec!["remote/".to_string(), "cfg/".to_string()],
            machine_names: vec!["deck".to_string()],
            app_buildid_hwm: 555,
        };
        let parsed =
            CCloudGetAppFileChangelistResponse::deserialize(&response.serialize()).unwrap();
        assert_eq!(parsed, response);
    }

    #[test]
    fn download_response_roundtrips_headers() {
        let response = CCloudClientFileDownloadResponse {
            appid: 480,
            file_size: 128,
            raw_file_size: 100,
            sha_file: vec![9; 20],
            time_stamp: 1700000001,
            encrypted: true,
            file_type: 2,
            use_https: true,
            url_host: "cloud.example".to_string(),
            url_path: "/download".to_string(),
            request_headers: vec![CCloudHttpHeader {
                name: "Authorization".to_string(),
                value: "Bearer token".to_string(),
            }],
            explicit_delete: false,
        };
        let parsed = CCloudClientFileDownloadResponse::deserialize(&response.serialize()).unwrap();
        assert_eq!(parsed, response);
    }

    #[test]
    fn upload_requests_and_response_roundtrip() {
        let begin = CCloudClientBeginFileUploadRequest {
            appid: 480,
            file_size: 4096,
            raw_file_size: 4000,
            file_sha: vec![7; 20],
            time_stamp: 1700000002,
            filename: "remote/save.dat".to_string(),
            platforms_to_sync: 3,
            cell_id: 42,
            can_encrypt: true,
            is_shared_file: true,
            upload_batch_id: 77,
        };
        assert_eq!(
            CCloudClientBeginFileUploadRequest::deserialize(&begin.serialize()).unwrap(),
            begin
        );

        let response = CCloudClientBeginFileUploadResponse {
            encrypt_file: true,
            block_requests: vec![CCloudUploadBlockRequest {
                url_host: "upload.example".to_string(),
                url_path: "/block".to_string(),
                use_https: true,
                http_method: 2,
                request_headers: vec![CCloudHttpHeader {
                    name: "x-goog-hash".to_string(),
                    value: "crc32c=abc".to_string(),
                }],
                block_offset: 4096,
                block_length: 1024,
                explicit_body_data: vec![1, 2, 3, 4],
                may_parallelize: true,
            }],
        };
        assert_eq!(
            CCloudClientBeginFileUploadResponse::deserialize(&response.serialize()).unwrap(),
            response
        );

        let commit = CCloudClientCommitFileUploadRequest {
            transfer_succeeded: true,
            appid: 480,
            file_sha: vec![7; 20],
            filename: "remote/save.dat".to_string(),
        };
        assert_eq!(
            CCloudClientCommitFileUploadRequest::deserialize(&commit.serialize()).unwrap(),
            commit
        );
    }

    #[test]
    fn upload_block_request_decodes_valve_wire_layout() {
        let mut raw = Vec::new();
        {
            let mut w = Writer::new(&mut raw);
            w.string_field(1, "upload.example");
            w.string_field(2, "/block");
            w.bool_field(3, true);
            w.uint32_field(4, 2);
            w.submessage_field(5, &CCloudHttpHeader {
                name: "x-goog-hash".to_string(),
                value: "crc32c=abc".to_string(),
            }.serialize());
            w.uint64_field(6, 4096);
            w.uint32_field(7, 1024);
            w.bytes_field(8, &[1, 2, 3, 4]);
            w.bool_field(9, true);
        }
        let parsed = CCloudUploadBlockRequest::deserialize(&raw).unwrap();
        assert_eq!(parsed.url_host, "upload.example");
        assert_eq!(parsed.url_path, "/block");
        assert!(parsed.use_https);
        assert_eq!(parsed.http_method, 2);
        assert_eq!(parsed.request_headers.len(), 1);
        assert_eq!(parsed.block_offset, 4096);
        assert_eq!(parsed.block_length, 1024);
        assert_eq!(parsed.explicit_body_data, vec![1, 2, 3, 4]);
        assert!(parsed.may_parallelize);
    }

    #[test]
    fn commit_response_and_delete_request_roundtrip() {
        let committed = CCloudClientCommitFileUploadResponse {
            file_committed: true,
        };
        assert_eq!(
            CCloudClientCommitFileUploadResponse::deserialize(&committed.serialize()).unwrap(),
            committed
        );

        let delete = CCloudClientDeleteFileRequest {
            appid: 480,
            filename: "remote/old.dat".to_string(),
        };
        assert_eq!(
            CCloudClientDeleteFileRequest::deserialize(&delete.serialize()).unwrap(),
            delete
        );
    }
}
