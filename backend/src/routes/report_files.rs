//! Pictures and videos that a chat adds to a report. ChatGPT gives addresses of the files in the conversation, and they are
//! fetched from there. Any other chat asks for an address to which it, or the user in a browser, can send them.
use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, Multipart, State},
    http::{HeaderMap, StatusCode, header},
    response::{IntoResponse, Response},
    routing::get,
};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use chrono::{DateTime, TimeDelta, Utc};
use futures_util::TryStreamExt;
use reqwest::Url;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::time::Duration;
use uuid::Uuid;

use super::{
    oauth::{escape, page},
    reports::{MAX_BODY, MAX_FILE_BYTES, MAX_FILES, pmo},
};
use crate::{
    AppState,
    auth::Principal,
    error::{ApiError, ApiResult},
    extract::Path,
    http,
    pmo::{Pmo, PmoError},
};

const MINUTES: i64 = 15;
/// A chat waits about a minute for a tool.
const FETCH_TIMEOUT: Duration = Duration::from_secs(50);

pub fn routes() -> Router<AppState> {
    Router::new().route("/report-files/{sealed}", get(form).post(receive)).layer(DefaultBodyLimit::max(MAX_BODY))
}

#[derive(Default, Serialize)]
pub struct Outcome {
    attached: Vec<String>,
    not_attached: Vec<NotAttached>,
}

#[derive(Serialize)]
struct NotAttached {
    name: String,
    why: String,
}

impl Outcome {
    fn add(&mut self, name: String, result: Result<(), String>) {
        match result {
            Ok(()) => self.attached.push(name),
            Err(why) => self.not_attached.push(NotAttached { name, why }),
        }
    }
}

async fn attach(
    pmo: &Pmo,
    key: &str,
    name: &str,
    chunks: impl futures_util::Stream<Item = Result<axum::body::Bytes, String>>,
) -> Result<(), String> {
    pmo.attach(key, name.to_owned(), chunks, MAX_FILE_BYTES).await.map_err(|e| match e {
        PmoError::Rejected(why) => why,
        PmoError::NotFound => "there is no such report".to_owned(),
        PmoError::Unavailable(e) => {
            tracing::warn!(reason = format!("{e:#}"), report = key, "file not attached");
            "the issue tracker does not answer; try again later".to_owned()
        }
    })
}

#[derive(Deserialize)]
pub struct FromChat {
    key: String,
    /// Not typed, because ChatGPT's app for phones may send only a text here, or nothing.
    #[serde(default)]
    files: Value,
}

#[derive(Deserialize)]
struct ChatFile {
    download_url: String,
    file_name: Option<String>,
}

/// Where ChatGPT keeps the files of conversations. Its documentation doesn't name the hosts; these are the ones seen in use.
/// Nothing else is called, so nobody can make the server fetch an address of their choice.
fn is_of_chatgpt(url: &Url) -> bool {
    let host = url.host_str().unwrap_or_default();
    url.scheme() == "https"
        && url.port().is_none()
        && url.username().is_empty()
        && url.password().is_none()
        && (host == "chatgpt.com"
            || host.ends_with(".oaiusercontent.com")
            || host
                .strip_suffix(".blob.core.windows.net")
                .is_some_and(|account| account.starts_with("oaisdmntpr") && !account.contains('.')))
}

/// Adds the files that ChatGPT gave from the conversation.
pub async fn from_chat(state: &AppState, user: &Principal, given: &FromChat) -> ApiResult<Outcome> {
    let pmo = pmo(state)?;
    let files = given.files.as_array().map(Vec::as_slice).unwrap_or_default();
    if files.is_empty() || files.len() > MAX_FILES {
        return Err(ApiError::BadRequest(format!(
            "files: from 1 to {MAX_FILES} at once. If the user gave files and this chat didn't pass them on, try once more, then use file_upload_address"
        )));
    }
    pmo.limiter.check(user.id).map_err(ApiError::TooManyRequests)?;
    let report = pmo.find(&given.key).await?;
    let http = http::client_for_files(is_of_chatgpt).map_err(ApiError::Internal)?;
    let mut outcome = Outcome::default();
    for file in files {
        let Ok(file) = ChatFile::deserialize(file) else {
            let why = "this chat gave no address of the file; use file_upload_address";
            outcome.add("file".to_owned(), Err(why.to_owned()));
            continue;
        };
        let name = file.file_name.filter(|n| !n.is_empty()).unwrap_or_else(|| "file".to_owned());
        let result = match known(&file.download_url) {
            Ok(url) => pass_on(&http, url, pmo, &report.key, &name).await,
            Err(why) => Err(why),
        };
        outcome.add(name, result);
    }
    Ok(outcome)
}

/// The address opens the file to anyone, so it is never logged; its host is, to know when ChatGPT moves.
fn known(url: &str) -> Result<Url, String> {
    let url = Url::parse(url).ok();
    url.clone().filter(is_of_chatgpt).ok_or_else(|| {
        tracing::warn!(host = url.as_ref().and_then(Url::host_str), "a file at an unknown address");
        "the file is not at an address of ChatGPT; use file_upload_address".to_owned()
    })
}

async fn pass_on(http: &reqwest::Client, url: Url, pmo: &Pmo, key: &str, name: &str) -> Result<(), String> {
    match http.get(url).timeout(FETCH_TIMEOUT).send().await {
        Ok(response) if response.status() == StatusCode::OK => {
            let chunks = response.bytes_stream().map_err(|_| "the file broke off on its way".to_owned());
            attach(pmo, key, name, chunks).await
        }
        answer => {
            let status = answer.map(|r| r.status().as_u16()).unwrap_or_default();
            tracing::warn!(status, "ChatGPT did not give a file");
            Err("the file could not be fetched; use file_upload_address".to_owned())
        }
    }
}

/// What an address allows. It travels in the address itself, sealed.
#[derive(Serialize, Deserialize)]
struct Upload {
    report: String,
    user_id: Uuid,
    email: String,
    upload_until: DateTime<Utc>,
}

impl Upload {
    /// The one from an address, while it is valid and its user may use the API.
    fn open(state: &AppState, sealed: &str) -> Option<Self> {
        let upload: Self = serde_json::from_str(&state.sealer.open(&URL_SAFE_NO_PAD.decode(sealed).ok()?)?).ok()?;
        (upload.upload_until > Utc::now() && state.allowed.has(&upload.email)).then_some(upload)
    }
}

#[derive(Serialize)]
pub struct Address {
    address: String,
    valid_until: DateTime<Utc>,
    max_files_at_once: usize,
    max_file_mb: usize,
}

/// An address that takes files for one report, without signing in.
pub async fn address(state: &AppState, user: &Principal, key: &str) -> ApiResult<Address> {
    let url = state.public_url.as_deref();
    let url = url.ok_or_else(|| ApiError::Unavailable("PUBLIC_URL is not set on this server".to_owned()))?;
    let report = pmo(state)?.find(key).await?.key;
    let valid_until = Utc::now() + TimeDelta::minutes(MINUTES);
    let upload = Upload { report, user_id: user.id, email: user.email.clone(), upload_until: valid_until };
    let sealed = state.sealer.seal(&serde_json::to_string(&upload).expect("it serializes"));
    Ok(Address {
        address: format!("{url}/report-files/{}", URL_SAFE_NO_PAD.encode(sealed)),
        valid_until,
        max_files_at_once: MAX_FILES,
        max_file_mb: MAX_FILE_BYTES / 1024 / 1024,
    })
}

fn too_late(headers: &HeaderMap) -> Response {
    let status = StatusCode::NOT_FOUND;
    if !is_browser(headers) {
        return ApiError::NotFound("this address has expired; ask for a new one".to_owned()).into_response();
    }
    page(status, "Link wygasł", "<h1>Ten link wygasł</h1><p>Wróć do czatu i poproś o nowy.</p>")
}

fn is_browser(headers: &HeaderMap) -> bool {
    headers.get(header::ACCEPT).and_then(|v| v.to_str().ok()).is_some_and(|v| v.contains("text/html"))
}

/// The page where the user chooses files. It says nothing about the report but its key.
async fn form(State(state): State<AppState>, Path(sealed): Path<String>, headers: HeaderMap) -> Response {
    let Some(upload) = Upload::open(&state, &sealed) else { return too_late(&headers) };
    let key = escape(&upload.report);
    let body = format!(
        r#"<h1>Dodaj zdjęcia lub filmy do zgłoszenia {key}</h1>
<p>Najwyżej {MAX_FILES} pliki naraz, każdy do 50&nbsp;MB. Zobaczą je osoby, które czytają zgłoszenia, więc sprawdź, czy nie widać na nich treści snów.</p>
<form method="post" enctype="multipart/form-data"><input type="file" name="files" accept="image/*,video/*" multiple required aria-label="Zdjęcia lub filmy">
<button>Wyślij</button></form>"#
    );
    page(StatusCode::OK, "Dodaj pliki", &body)
}

async fn receive(
    State(state): State<AppState>,
    Path(sealed): Path<String>,
    headers: HeaderMap,
    mut form: Multipart,
) -> ApiResult<Response> {
    let Some(upload) = Upload::open(&state, &sealed) else { return Ok(too_late(&headers)) };
    let pmo = pmo(&state)?;
    pmo.limiter.check(upload.user_id).map_err(ApiError::TooManyRequests)?;
    let mut outcome = Outcome::default();
    let mut files = 0;
    loop {
        let field = match form.next_field().await {
            Ok(Some(field)) => field,
            Ok(None) => break,
            // What came before it is attached already.
            Err(e) => {
                outcome.add("file".to_owned(), Err(e.body_text()));
                break;
            }
        };
        // A browser sends an empty name when no file was chosen.
        let Some(name) = field.file_name().filter(|n| !n.is_empty()).map(str::to_owned) else { continue };
        files += 1;
        let result = if files > MAX_FILES {
            Err(format!("at most {MAX_FILES} files at once"))
        } else {
            attach(pmo, &upload.report, &name, field.map_err(|e| e.body_text())).await
        };
        outcome.add(name, result);
    }
    let status = if outcome.attached.is_empty() { StatusCode::UNPROCESSABLE_ENTITY } else { StatusCode::OK };
    if !is_browser(&headers) {
        return Ok((status, Json(outcome)).into_response());
    }
    let list = |names: Vec<&str>| names.into_iter().map(|n| format!("<li>{}</li>", escape(n))).collect::<String>();
    let mut body = String::new();
    if !outcome.attached.is_empty() {
        let names = list(outcome.attached.iter().map(String::as_str).collect());
        body += &format!("<h1>Dodano do zgłoszenia {}</h1><ul>{names}</ul>", escape(&upload.report));
    }
    if outcome.not_attached.is_empty() && !outcome.attached.is_empty() {
        body += "<p>Możesz zamknąć tę stronę i wrócić do czatu.</p>";
    } else {
        let names = list(outcome.not_attached.iter().map(|f| f.name.as_str()).collect());
        body += &format!(
            r#"<h1>Nie udało się dodać</h1><ul>{names}</ul><p>Dodać można zdjęcia i filmy do 50&nbsp;MB, najwyżej {MAX_FILES} naraz. <a href="">Spróbuj ponownie</a></p>"#
        );
    }
    Ok(page(status, "Dodaj pliki", &body))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn files_are_fetched_only_from_chatgpt() {
        let may = |url: &str| is_of_chatgpt(&Url::parse(url).unwrap());
        for right in [
            "https://files.oaiusercontent.com/file-1?sig=x",
            "https://sdmntprwestus.oaiusercontent.com/files/1/raw",
            "https://oaisdmntprnznorth.blob.core.windows.net/files/1",
            "https://chatgpt.com/backend-api/estuary/content?id=file_1",
        ] {
            assert!(may(right), "{right}");
        }
        for wrong in [
            "http://files.oaiusercontent.com/file-1",
            "https://files.oaiusercontent.com:8443/file-1",
            "https://a@files.oaiusercontent.com/file-1",
            "https://oaiusercontent.com.evil.example/file-1",
            "https://eviloaiusercontent.com/file-1",
            "https://chatgpt.com.evil.example/file-1",
            "https://evil.blob.core.windows.net/file-1",
            "https://oaisdmntpr.evil.blob.core.windows.net/file-1",
            "https://postgres:5432/",
            "https://127.0.0.1/",
            "file:///etc/passwd",
        ] {
            assert!(!may(wrong), "{wrong}");
        }
    }

    /// A server that is both where the file lies and the issue tracker, which repeats what it got in its refusal.
    #[tokio::test]
    async fn a_file_is_passed_on() {
        let tracker =
            |body: String| async move { (StatusCode::BAD_REQUEST, Json(serde_json::json!({ "message": body }))) };
        let router = Router::new()
            .route("/file", get(|| async { "a picture" }))
            .route("/moved", get(|| async { axum::response::Redirect::to("/file") }))
            .route("/elsewhere", get(|| async { axum::response::Redirect::to("http://localhost:1/") }))
            .route("/v1/issues/{key}/attachments", axum::routing::post(tracker));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, router).await });
        let pmo = Pmo::new(base.clone(), "x".to_owned(), "DREAMS".to_owned()).unwrap();
        let http = http::client_for_files(|url| url.host_str() == Some("127.0.0.1")).unwrap();
        for path in ["/file", "/moved"] {
            let url = Url::parse(&format!("{base}{path}")).unwrap();
            let got = pass_on(&http, url, &pmo, "DREAMS-1", "a.png").await.unwrap_err();
            assert!(got.contains("a.png") && got.contains("a picture"), "{got}");
        }
        for path in ["/elsewhere", "/missing"] {
            let url = Url::parse(&format!("{base}{path}")).unwrap();
            let got = pass_on(&http, url, &pmo, "DREAMS-1", "a.png").await.unwrap_err();
            assert!(got.contains("could not be fetched"), "{got}");
        }
    }
}
