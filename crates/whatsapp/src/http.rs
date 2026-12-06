//! whatsapp-rust's HTTP client (version check, media, large history sync blobs) on reqwest, so
//! WhatsApp shares the TLS stack and Android trust store matrix-sdk already uses, instead of
//! bundling ureq.

use std::time::Duration;

use async_trait::async_trait;
use reqwest::{Client, Method};
use whatsapp_rust::http::{HttpClient, HttpError, HttpRequest, HttpResponse};

pub(crate) struct ReqwestHttpClient {
    client: Client,
}

impl ReqwestHttpClient {
    pub(crate) fn new() -> Result<Self, reqwest::Error> {
        Ok(Self {
            client: Client::builder()
                .connect_timeout(Duration::from_secs(20))
                .timeout(Duration::from_secs(300))
                // whatsapp-rust checks where media comes from; it can't vouch for a redirect.
                .redirect(reqwest::redirect::Policy::none())
                .build()?,
        })
    }
}

#[async_trait]
impl HttpClient for ReqwestHttpClient {
    /// Must return `Ok` for any HTTP status (redirects included); whatsapp-rust inspects it itself.
    async fn execute(&self, request: HttpRequest) -> Result<HttpResponse, HttpError> {
        let method = Method::from_bytes(request.method.as_bytes()).map_err(HttpError::adapter)?;
        let mut builder = self.client.request(method, &request.url);
        for (name, value) in &request.headers {
            builder = builder.header(name, value);
        }
        if let Some(body) = request.body {
            builder = builder.body(body);
        }
        let response = builder.send().await.map_err(failed)?;
        let status_code = response.status().as_u16();
        let body = response.bytes().await.map_err(failed)?.to_vec();
        Ok(HttpResponse::new(status_code, body))
    }
}

/// A reqwest failure as whatsapp-rust's error (timeouts kept apart: it retries those).
fn failed(error: reqwest::Error) -> HttpError {
    if error.is_timeout() {
        HttpError::timeout(error)
    } else {
        HttpError::adapter(error)
    }
}
