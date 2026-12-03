//! whatsapp-rust's HTTP client (version check, media, large history sync blobs) on reqwest, so
//! WhatsApp shares the TLS stack and Android trust store matrix-sdk already uses, instead of
//! bundling ureq.

use std::time::Duration;

use async_trait::async_trait;
use reqwest::{Client, Method};
use whatsapp_rust::http::{HttpClient, HttpRequest, HttpResponse};

pub(crate) struct ReqwestHttpClient {
    client: Client,
}

impl ReqwestHttpClient {
    pub(crate) fn new() -> Result<Self, reqwest::Error> {
        Ok(Self {
            client: Client::builder()
                .connect_timeout(Duration::from_secs(20))
                .timeout(Duration::from_secs(300))
                .build()?,
        })
    }
}

#[async_trait]
impl HttpClient for ReqwestHttpClient {
    /// Must return `Ok` for any HTTP status; whatsapp-rust inspects it itself.
    async fn execute(&self, request: HttpRequest) -> whatsapp_rust::anyhow::Result<HttpResponse> {
        let method = Method::from_bytes(request.method.as_bytes())?;
        let mut builder = self.client.request(method, &request.url);
        for (name, value) in &request.headers {
            builder = builder.header(name, value);
        }
        if let Some(body) = request.body {
            builder = builder.body(body);
        }
        let response = builder.send().await?;
        let status_code = response.status().as_u16();
        let body = response.bytes().await?.to_vec();
        Ok(HttpResponse { status_code, body })
    }
}
