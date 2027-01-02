//! The journal for chats (ChatGPT, Claude), over the Model Context Protocol. The tools read, propose,
//! and report ideas and bugs. Nothing here decides about proposals or changes the journal.
use std::sync::Arc;

use axum::{
    Router,
    extract::{Request, State},
    http::{HeaderValue, StatusCode, header, request::Parts},
    middleware::{Next, from_fn_with_state},
    response::{IntoResponse, Response},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use rmcp::{
    ErrorData, RoleServer, ServerHandler,
    model::{
        CallToolRequestParams, CallToolResponse, CallToolResult, ContentBlock, Implementation, JsonObject,
        ListToolsResult, MetaObject, PaginatedRequestParams, ServerCapabilities, ServerConfig, Tool, ToolAnnotations,
    },
    service::RequestContext,
    transport::streamable_http_server::{
        StreamableHttpServerConfig, StreamableHttpService, session::local::LocalSessionManager,
    },
};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use uuid::Uuid;

use super::{agent, dreams, oauth::SCOPE, photos, report_files, reports};
use crate::{
    AppState,
    auth::Principal,
    browse::{Days, Journal, MAX_READ, Search},
    error::{ApiError, ApiResult},
    extract::{Json, Path, Query},
};

/// The rules a chat gets with the tools.
const RULES: &str = include_str!("../../skills/dreams/MCP.md");

pub fn routes(state: &AppState) -> Router<AppState> {
    let server = Server(state.clone());
    // Each request stands alone, so a new version of the API can take over at any moment. The names of hosts are checked by
    // Traefik, and a request without a token gets nowhere.
    let config = StreamableHttpServerConfig::default()
        .with_legacy_session_mode(false)
        .with_json_response(true)
        .with_max_request_body_bytes(dreams::MAX_IMPORT)
        .disable_allowed_hosts();
    let service =
        StreamableHttpService::new(move || Ok(server.clone()), Arc::new(LocalSessionManager::default()), config);
    Router::new().route_service("/mcp", service).route_layer(from_fn_with_state(state.clone(), only_chats))
}

/// Finds out whose journal it is before anything is read, and tells a chat without access where to get it.
async fn only_chats(State(state): State<AppState>, mut request: Request, next: Next) -> Response {
    match Principal::of_chat(request.headers(), &state).await {
        Ok(user) => {
            request.extensions_mut().insert(user);
            next.run(request).await
        }
        Err(e) => {
            let mut response = e.into_response();
            if response.status() == StatusCode::UNAUTHORIZED
                && let Some(url) = &state.public_url
                && let Ok(value) = HeaderValue::from_str(&format!(
                    r#"Bearer resource_metadata="{url}/.well-known/oauth-protected-resource/mcp", scope="{SCOPE}""#
                ))
            {
                response.headers_mut().insert(header::WWW_AUTHENTICATE, value);
            }
            response
        }
    }
}

#[derive(Clone)]
struct Server(AppState);

impl ServerHandler for Server {
    fn get_info(&self) -> ServerConfig {
        ServerConfig::new(ServerCapabilities::builder().enable_tools().build())
            .with_server_info(
                Implementation::new("atlas-wnetrza", env!("CARGO_PKG_VERSION")).with_title("Atlas Wnętrza"),
            )
            .with_instructions(RULES)
    }

    async fn list_tools(
        &self,
        _: Option<PaginatedRequestParams>,
        _: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        Ok(ListToolsResult::with_all_items(tools()))
    }

    async fn call_tool(
        &self,
        call: CallToolRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let user = context.extensions.get::<Parts>().and_then(|p| p.extensions.get::<Principal>()).cloned();
        let user = user.ok_or_else(|| ErrorData::internal_error("nobody is signed in", None))?;
        let given = Value::Object(call.arguments.unwrap_or_default());
        if call.name == "look_at_photo" {
            return Ok(match self.photo(&user, given).await {
                Ok(shown) => CallToolResult::success(shown),
                Err(e) => CallToolResult::error(vec![ContentBlock::text(e.message())]),
            }
            .into());
        }
        let Some(answer) = self.call(&call.name, user, given).await else {
            return Err(ErrorData::invalid_params("there is no such tool", None));
        };
        Ok(match answer {
            Ok(text) => CallToolResult::success(vec![ContentBlock::text(text)]),
            Err(e) => CallToolResult::error(vec![ContentBlock::text(e.message())]),
        }
        .into())
    }
}

#[derive(Deserialize)]
struct Ids {
    ids: Vec<Uuid>,
}

#[derive(Deserialize)]
struct OnePhoto {
    id: Uuid,
}

#[derive(Deserialize)]
struct ReportKey {
    key: String,
}

fn read<T: DeserializeOwned>(given: Value) -> ApiResult<T> {
    serde_json::from_value(given).map_err(|e| ApiError::BadRequest(e.to_string()))
}

fn told(answer: &impl Serialize) -> ApiResult<String> {
    serde_json::to_string(answer).map_err(|e| ApiError::Internal(e.into()))
}

impl Server {
    /// The answer of a tool, or `None` when there is no such tool.
    async fn call(&self, name: &str, user: Principal, given: Value) -> Option<ApiResult<String>> {
        Some(match name {
            "journal_overview" => self.overview(&user).await,
            "search_dreams" => self.search(&user, given).await,
            "read_dreams" => self.read(&user, given).await,
            "read_waking_days" => self.days(&user, given).await,
            "propose_additions" => self.propose_additions(user, given).await,
            "propose_dreams" => self.propose_dreams(user, given).await,
            "list_proposed_dreams" => self.proposed_dreams(user, given).await,
            "search_reports" => self.reports(user, given).await,
            "read_report_comments" => self.report_comments(user, given).await,
            "report_idea_or_bug" => self.report(&user, given).await,
            "attach_to_report" => self.attach(&user, given).await,
            "file_upload_address" => self.upload_address(&user, given).await,
            _ => return None,
        })
    }

    async fn journal(&self, user: &Principal) -> ApiResult<Journal> {
        Ok(Journal::new(agent::records(&mut *self.0.db.acquire().await?, user.id).await?))
    }

    async fn overview(&self, user: &Principal) -> ApiResult<String> {
        let tools = tools();
        let mut now = tools_now(&tools);
        now["additions"] = additions(&tools).clone();
        told(&WithTools { answer: self.journal(user).await?.overview(), tools_now: now })
    }

    async fn search(&self, user: &Principal, given: Value) -> ApiResult<String> {
        let search: Search = read(given)?;
        told(&WithTools { answer: self.journal(user).await?.search(&search), tools_now: tools_now(&tools()) })
    }

    async fn read(&self, user: &Principal, given: Value) -> ApiResult<String> {
        let Ids { ids } = read(given)?;
        if ids.is_empty() || ids.len() > MAX_READ {
            return Err(ApiError::BadRequest(format!("ids: from 1 to {MAX_READ} at once")));
        }
        told(&self.journal(user).await?.read(&ids))
    }

    async fn photo(&self, user: &Principal, given: Value) -> ApiResult<Vec<ContentBlock>> {
        let OnePhoto { id } = read(given)?;
        let jpeg = photos::for_chat(&self.0, user.id, id).await?;
        Ok(vec![
            ContentBlock::text(told(&json!({ "photo": id }))?),
            ContentBlock::image(STANDARD.encode(jpeg), "image/jpeg"),
        ])
    }

    async fn days(&self, user: &Principal, given: Value) -> ApiResult<String> {
        let days: Days = read(given)?;
        told(&self.journal(user).await?.days(&days))
    }

    async fn propose_additions(&self, user: Principal, given: Value) -> ApiResult<String> {
        told(&agent::propose(State(self.0.clone()), user, Json(read(given)?)).await?.0)
    }

    async fn propose_dreams(&self, user: Principal, given: Value) -> ApiResult<String> {
        told(&dreams::propose(State(self.0.clone()), user, Json(read(given)?)).await?.0)
    }

    async fn proposed_dreams(&self, user: Principal, given: Value) -> ApiResult<String> {
        let counts = dreams::report(State(self.0.clone()), user.clone()).await?.0;
        let page = dreams::list(State(self.0.clone()), user, Query(read(given)?)).await?.0;
        told(&json!({ "counts": counts, "page": page }))
    }

    async fn reports(&self, user: Principal, given: Value) -> ApiResult<String> {
        let options = reports::options(State(self.0.clone()), user.clone()).await?.0;
        let found = reports::list(State(self.0.clone()), user, Query(read(given)?)).await?.0;
        told(&json!({ "options": options, "found": found }))
    }

    async fn report_comments(&self, user: Principal, given: Value) -> ApiResult<String> {
        let ReportKey { key } = read(given)?;
        told(&reports::comments(State(self.0.clone()), user, Path(key)).await?.0)
    }

    async fn report(&self, user: &Principal, given: Value) -> ApiResult<String> {
        told(&reports::send(&self.0, user, &read(given)?).await?)
    }

    async fn attach(&self, user: &Principal, given: Value) -> ApiResult<String> {
        told(&report_files::from_chat(&self.0, user, &read(given)?).await?)
    }

    async fn upload_address(&self, user: &Principal, given: Value) -> ApiResult<String> {
        let ReportKey { key } = read(given)?;
        told(&report_files::address(&self.0, user, &key).await?)
    }
}

/// Chats keep the list of tools from the day they were connected, and nobody tells the user that it is old. Answers are
/// always fresh, so the ones a conversation starts with say what there is now.
#[derive(Serialize)]
struct WithTools<T> {
    #[serde(flatten)]
    answer: T,
    tools_now: Value,
}

const IF_OLD: &str = "What this server can do today. Your own list of tools may be older, from the day the user connected this chat. If it has all of this, don't mention it. Insights (Wewnętrzne odkrycia), rituals and synchronicities are the `entries` in read_waking_days, and those connected with a dream are also in read_dreams. If a kind of addition is missing from your propose_additions, you can still send it there: its fields are in `additions` in journal_overview. If that fails, or the user needs a tool that you don't have, tell them that their chat has an old list and how to refresh it: in ChatGPT, open https://chatgpt.com/plugins, choose Atlas and Refresh; in Claude, disconnect Atlas in https://claude.ai/customize/connectors and connect it again. Then start a new conversation.";

/// The kinds of `propose_additions` with their fields, as the list of tools has them.
fn additions(tools: &[Tool]) -> &Value {
    let tool = tools.iter().find(|t| t.name == "propose_additions").expect("the tool");
    &tool.input_schema["properties"]["proposals"]["items"]["oneOf"]
}

fn tools_now(tools: &[Tool]) -> Value {
    let kinds: Vec<&Value> = additions(tools)
        .as_array()
        .expect("a list")
        .iter()
        .flat_map(|kind| match &kind["properties"]["type"] {
            one if one["const"].is_string() => vec![&one["const"]],
            many => many["enum"].as_array().expect("the kinds").iter().collect(),
        })
        .collect();
    let names: Vec<&str> = tools.iter().map(|t| &*t.name).collect();
    json!({ "about": IF_OLD, "tools": names, "kinds_of_additions": kinds })
}

/// What a tool does, for the chat to decide whether to ask the user first.
#[derive(Clone, Copy, PartialEq)]
enum Does {
    Read,
    /// Adds something that waits for the user, the same only once.
    Propose,
    /// Sends something out of the journal's reach.
    Report,
}

fn tool(name: &'static str, title: &str, does: Does, description: &'static str, fields: Value, needed: Value) -> Tool {
    let object = |value: Value| -> JsonObject { serde_json::from_value(value).expect("an object") };
    let schema = json!({ "type": "object", "properties": fields, "required": needed, "additionalProperties": false });
    let access = json!({ "securitySchemes": [{ "type": "oauth2", "scopes": [SCOPE] }] });
    let hints = ToolAnnotations::with_title(title)
        .read_only(does == Does::Read)
        .destructive(false)
        .idempotent(does != Does::Report)
        .open_world(does == Does::Report);
    Tool::new(name, description, object(schema))
        .with_title(title)
        .with_annotations(hints)
        .with_meta(MetaObject(object(access)))
}

/// ChatGPT puts the files of the conversation in the fields named in `openai/fileParams`, and wants their schema exactly like
/// this: https://developers.openai.com/apps-sdk/reference
fn attach_tool() -> Tool {
    let text = json!({ "type": "string" });
    let file = json!({
        "type": "object",
        "properties": { "download_url": text, "file_id": text, "mime_type": text, "file_name": text },
        "required": ["download_url", "file_id"],
    });
    let mut tool = tool(
        "attach_to_report",
        "Dołącz zdjęcia lub filmy do zgłoszenia",
        Does::Report,
        "Adds pictures and videos that the user gave in this conversation to a report. Only for ChatGPT, which fills in `files` from the conversation; never write an address there yourself. In another chat, or when a file is in `not_attached`, use file_upload_address. The files leave the journal like the report does, and other users can see them: look at them first, and if a dream or anything else private is visible, tell the user and wait for their yes.",
        json!({
            "key": { "type": "string", "description": "The report's key, from report_idea_or_bug or search_reports" },
            "files": { "type": "array", "minItems": 1, "maxItems": reports::MAX_FILES, "items": file, "description": "PNG, JPEG, GIF, WebP, HEIC, AVIF, MP4, MOV or WebM, up to 50 MB each" },
        }),
        json!(["key", "files"]),
    );
    tool.meta.get_or_insert_default().0.insert("openai/fileParams".to_owned(), json!(["files"]));
    tool
}

fn tools() -> Vec<Tool> {
    let text = |about: &str| json!({ "type": "string", "description": about });
    let day = |about: &str| json!({ "type": "string", "format": "date", "description": about });
    let one_of = |words: &[&str], about: &str| json!({ "type": "string", "enum": words, "description": about });
    let whole = |from: i64, to: i64, about: &str| json!({ "type": "integer", "minimum": from, "maximum": to, "description": about });
    let intensity = one_of(&["light", "clear", "strong"], "Leave it out when nobody said");
    let element_kind = one_of(
        &["symbol", "person", "place", "archetype", "motif"],
        "What it is. A `motif` is a situation or a theme that comes back under different forms, such as being late; a `symbol` is a thing or an image, such as water",
    );
    vec![
        tool(
            "journal_overview",
            "Przegląd dziennika",
            Does::Read,
            "How many dreams there are and from when, which symbols, people, places, archetypes, motifs and emotions come back in them and in how many dreams, what the user wrote about each in their dictionary (`meaning`, the latest last, `associations`, `motto`, `related`), which hypotheses of a chat they let in (`hypotheses`, not their words), and how many insights, rituals and synchronicities there are. A good first step.",
            json!({}),
            json!([]),
        ),
        tool(
            "search_dreams",
            "Szukaj snów",
            Does::Read,
            "Finds dreams, the newest first, with the beginning of each. Without any field it lists all. Read whole texts with read_dreams.",
            json!({
                "query": text("Words that all have to be in the dream's title, text, notes, symbols or emotions. Parts of words match and Polish marks don't matter, so give the stem without its ending: `rzek` finds rzeka, rzekę and rzeki"),
                "element": text("The whole name of a symbol, person, place, archetype or motif, from journal_overview"),
                "feeling": text("The whole name of an emotion, from journal_overview"),
                "from": day("The first day, YYYY-MM-DD"),
                "to": day("The last day, YYYY-MM-DD"),
                "limit": whole(1, 100, "30 when left out"),
                "offset": { "type": "integer", "minimum": 0, "description": "How many to skip, for the next page while `more` is true" },
            }),
            json!([]),
        ),
        tool(
            "read_dreams",
            "Przeczytaj sny",
            Does::Read,
            "Whole dreams with their notes, emotions, symbols, the dreams the user connected them with, and as `entries` the insights, rituals and synchronicities about them. Ask again for those in `left_out`. The kinds of notes: `edited` (a tidied version), `association`, `interpretation`, `reflection`, and `title`, a proposed one. The origin of an interpretation: `own`, `archive`, `reading`, `agent`.",
            json!({ "ids": { "type": "array", "items": { "type": "string", "format": "uuid" }, "minItems": 1, "maxItems": MAX_READ, "description": "From search_dreams" } }),
            json!(["ids"]),
        ),
        tool(
            "read_waking_days",
            "Samopoczucie, refleksje, odkrycia i rytuały",
            Does::Read,
            "How the user felt when awake, day by day, and their notes that are not about a dream or a symbol. A `summary` is of the month that starts on its day. Also the `entries` they keep apart from dreams, with their notes, emotions, connections and ids of photos: an `insight` (Wewnętrzne odkrycia) is what they understood about themselves, maybe years ago; a `ritual` is proposed, planned or done; a `synchronicity` has the day of a dream or a foreboding, and of what happened later. Entries without a day always come, and the others by their days, so leave out both fields to get all.",
            json!({ "from": day("The first day, YYYY-MM-DD"), "to": day("The last day, YYYY-MM-DD") }),
            json!([]),
        ),
        tool(
            "look_at_photo",
            "Obejrzyj zdjęcie",
            Does::Read,
            "One photo of a ritual, from the `photos` of an entry in read_waking_days or read_dreams. Look only when the user asks about it or what you do for them needs it. Describe what is there, and don't guess who a person is or what they feel.",
            json!({ "id": { "type": "string", "format": "uuid", "description": "From `photos`" } }),
            json!(["id"]),
        ),
        tool(
            "propose_additions",
            "Zaproponuj dodatki do snów",
            Does::Propose,
            "Proposes additions to dreams that are in the journal: a title, a tidied version of the text, an association or a reflection that the user said, an interpretation, an emotion, a symbol, person, place, archetype or motif, or a connection with another dream; also a summary of a month, an insight of the user (Ja → Wewnętrzne odkrycia), and an entry of their own dictionary of symbols and motifs (Atlas). They wait in the app, in Dziś → Do akceptacji, for the user's decision; the original stays. Show the user first and wait for their yes. All are saved or, on a mistake, none.",
            json!({ "proposals": { "type": "array", "minItems": 1, "maxItems": 200, "items": { "oneOf": [
                {
                    "type": "object", "required": ["dream_id", "type", "text"],
                    "properties": {
                        "dream_id": text("From search_dreams"),
                        "type": one_of(&["edited", "title"], "A tidied version of the text, or a short title for a dream; one that has a title keeps it unless the user accepts yours"),
                        "text": text("In Polish"),
                    },
                },
                {
                    "type": "object", "required": ["dream_id", "type", "text"],
                    "properties": {
                        "dream_id": text("From search_dreams"),
                        "type": one_of(&["association", "reflection"], "What the dream reminds the user of, or their own thought about it. Only what they said in this conversation, in the first person and close to their words, never yours"),
                        "text": text("In Polish"),
                    },
                },
                {
                    "type": "object", "required": ["dream_id", "type", "text", "origin"],
                    "properties": {
                        "dream_id": text("From search_dreams"),
                        "type": { "const": "interpretation" },
                        "origin": one_of(&["agent", "archive"], "`agent` for a new one, from you; `archive` for an old one that the user gave you from their notes, copied as it was"),
                        "text": text("In Polish. A new one is worded as a hypothesis"),
                    },
                },
                {
                    "type": "object", "required": ["dream_id", "type", "other_id", "why"],
                    "properties": {
                        "dream_id": text("From search_dreams"),
                        "type": { "const": "link" },
                        "other_id": text("The other dream, from search_dreams"),
                        "why": text("What both dreams have in common, in Polish, in one sentence; the user sees it"),
                    },
                },
                {
                    "type": "object", "required": ["type", "month", "text"],
                    "properties": {
                        "type": { "const": "summary" },
                        "month": text("The month, like `2026-12`"),
                        "text": text("In Polish: what came back in the dreams of that month, from the journal only. Hypotheses are worded as such"),
                    },
                },
                {
                    "type": "object", "required": ["type", "text"],
                    "properties": {
                        "type": { "const": "insight" },
                        "text": text("Something the user understood about themselves, now or years ago: their own words from this conversation or from notes they gave you, in Polish, never yours"),
                        "day": day("When it came to them, also long ago. Ask, and leave it out when they don't know; if they know only the year, say so in `context`"),
                        "day_certain": { "type": "boolean", "description": "false when the user isn't sure of the day" },
                        "context": text("What was going on then, as the user told it"),
                        "dream_ids": { "type": "array", "items": { "type": "string", "format": "uuid" }, "maxItems": 20, "description": "Dreams that the user connects it with, from search_dreams" },
                        "interpretation": text("Yours, if the user wants one: a hypothesis, in Polish. It is kept apart from their words, and they decide about it separately"),
                    },
                },
                {
                    "type": "object", "required": ["dream_id", "type", "phase", "name"],
                    "properties": {
                        "dream_id": text("From search_dreams"),
                        "type": { "const": "feeling" },
                        "phase": one_of(&["during", "after"], "During the dream or after waking up"),
                        "name": text("An emotion that the text or the user names, never a guess"),
                        "intensity": intensity,
                    },
                },
                {
                    "type": "object", "required": ["dream_id", "type", "kind", "name"],
                    "properties": {
                        "dream_id": text("From search_dreams"),
                        "type": { "const": "element" },
                        "kind": element_kind,
                        "name": text("Use the name from journal_overview when it is there"),
                    },
                },
                {
                    "type": "object", "required": ["type", "kind", "name"],
                    "properties": {
                        "type": { "const": "atlas_entry" },
                        "kind": element_kind,
                        "name": text("In Polish. From journal_overview when it is there, and then this adds to that entry; otherwise it is a new one"),
                        "meaning": text("What it means to the user now: their own words from this conversation, never yours. The earlier meanings stay"),
                        "associations": { "type": "array", "items": { "type": "string" }, "maxItems": 20, "description": "What it reminds the user of, each on its own; also only their words" },
                        "motto": text("One sentence of the user's that says what it is for them"),
                        "hypothesis": text("Yours, if the user wants one: worded as a hypothesis, in Polish. It is shown apart from their words"),
                        "related": { "type": "array", "maxItems": 20, "description": "Other entries it belongs with", "items": {
                            "type": "object", "required": ["kind", "name", "why"],
                            "properties": {
                                "kind": element_kind,
                                "name": text("Use the name from journal_overview when it is there"),
                                "why": text("What connects them, in Polish, in one sentence; the user sees it"),
                            },
                        } },
                        "dream_ids": { "type": "array", "items": { "type": "string", "format": "uuid" }, "maxItems": 100, "description": "Dreams it is in, from search_dreams. Only where the text or the user says so" },
                    },
                },
            ] } } }),
            json!(["proposals"]),
        ),
        tool(
            "propose_dreams",
            "Zaproponuj nowe sny",
            Does::Propose,
            "Proposes whole dreams that aren't in the journal yet: one the user just told you, or many from their notes. They wait in the app, in Dziś → Do akceptacji, until the user accepts them. Never make a dream up. Show the user first and wait for their yes; for many, send a dry run before. The answer says what is wrong with each and what looks like a repetition. Sending the same again adds nothing twice.",
            json!({
                "dry_run": { "type": "boolean", "description": "Checks everything and saves nothing" },
                "dreams": { "type": "array", "minItems": 1, "maxItems": 100, "items": {
                    "type": "object",
                    "required": ["source", "external_id", "kind", "day", "day_certain"],
                    "additionalProperties": false,
                    "properties": {
                        "source": text("Where it is from; the user sees it. The same for a whole source, such as `Zeszyt 2019`, or `Rozmowa` for a dream told here"),
                        "external_id": text("Its own id in that source, the same each time it is sent: a page or file name with a number, or for a dream told here the day with a number, such as `2026-12-31/1`"),
                        "kind": one_of(&["dream", "not_remembered"], "`not_remembered` is a night whose dream was lost; it has only a day, feelings `after` and reflections"),
                        "day": day("YYYY-MM-DD, the day of waking up. Ask the user when you don't know"),
                        "day_certain": { "type": "boolean", "description": "false when the user isn't sure of the day" },
                        "original": text("Needed for a dream: the user's own words to the letter"),
                        "title": text("The one that the user gave, or yours with `title_by_agent`"),
                        "title_by_agent": { "type": "boolean", "description": "true when the title is your proposal; the user sees that and can change it" },
                        "recall": one_of(&["clear", "fragment"], "Leave it out when nobody said"),
                        "notes": { "type": "array", "maxItems": 100, "items": {
                            "type": "object", "required": ["kind", "text"], "additionalProperties": false,
                            "properties": {
                                "kind": one_of(&["edited", "interpretation", "association", "reflection"], "Associations and reflections are only ever the user's own words"),
                                "origin": one_of(&["own", "archive", "reading", "agent"], "Whose an interpretation is, and needed there: the user's, an old one from the source, from a book, or yours. Not for associations and reflections"),
                                "day": day("When it was written, if known"),
                                "text": text("The note"),
                            },
                        } },
                        "feelings": { "type": "array", "maxItems": 100, "items": {
                            "type": "object", "required": ["phase", "name"], "additionalProperties": false,
                            "properties": {
                                "phase": one_of(&["during", "after"], "During the dream or after waking up"),
                                "name": text("An emotion that the text or the user names, never a guess"),
                                "intensity": intensity,
                            },
                        } },
                        "elements": { "type": "array", "maxItems": 100, "items": {
                            "type": "object", "required": ["kind", "name"], "additionalProperties": false,
                            "properties": { "kind": element_kind, "name": text("Use the name from journal_overview when it is there") },
                        } },
                    },
                } },
            }),
            json!(["dreams"]),
        ),
        tool(
            "list_proposed_dreams",
            "Zaproponowane nowe sny",
            Does::Read,
            "The whole dreams that were proposed: how many wait, were accepted or rejected, and a page of them. A rejected one is not to be proposed again unless the user asks.",
            json!({
                "status": one_of(&["waiting", "accepted", "rejected"], "`waiting` when left out"),
                "source": text("Only from this source"),
                "after": text("The `id` of the last one of the page before, while `more` is true"),
                "limit": whole(1, 100, "50 when left out"),
            }),
            json!([]),
        ),
        tool(
            "search_reports",
            "Zgłoszenia pomysłów i błędów",
            Does::Read,
            "Ideas for the app Atlas Wnętrza and its bugs that its users reported, and the types and platforms a report can have. It has nothing to do with dreams. Look here before you report something.",
            json!({
                "q": text("Words to look for"),
                "status": one_of(&["open", "closed"], "Both when left out"),
                "limit": whole(1, 50, "20 when left out"),
                "offset": { "type": "integer", "minimum": 0 },
            }),
            json!([]),
        ),
        tool(
            "read_report_comments",
            "Odpowiedzi na zgłoszenie",
            Does::Read,
            "The answers to one report, the oldest first.",
            json!({ "key": text("The report's key, from search_reports") }),
            json!(["key"]),
        ),
        tool(
            "report_idea_or_bug",
            "Zgłoś pomysł lub błąd",
            Does::Report,
            "Reports an idea for the app or a bug of it, only when the user asks. It leaves the journal: it goes to the app's issue tracker with the user's name and e-mail address, and other users can read it. Never put anything from the journal in it, also not as an example. Show the user the text first and wait for their yes. The answer has the report's `key`; pictures and videos are added to it afterwards, with attach_to_report or file_upload_address.",
            json!({
                "type": text("The id of a type from the options in search_reports"),
                "title": { "type": "string", "minLength": 3, "maxLength": 200 },
                "description": { "type": "string", "maxLength": 5000 },
                "platform": text("The id of a platform from the same options"),
            }),
            json!(["type", "title"]),
        ),
        attach_tool(),
        tool(
            "file_upload_address",
            "Adres do wysłania plików",
            Does::Report,
            "An address that takes pictures and videos for one report for 15 minutes. Use it when attach_to_report can't be used or didn't get the files. If you can run programs and have the file, send it yourself: `curl -F files=@picture.png ADDRESS`. If you can't, or that fails, give the user the address as a link: it opens a page where they choose the files. Whoever has the address can add files to the report, so give it to nobody else.",
            json!({ "key": text("The report's key, from report_idea_or_bug or search_reports") }),
            json!(["key"]),
        ),
    ]
}
