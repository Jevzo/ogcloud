use std::time::Duration;

use crate::support::{FakeNetwork, Fault};
use ogcloud_desktop::greeting::{GreetingError, has_dashboard, is_ogcloud};
use tokio::time::timeout;

#[tokio::test]
async fn an_ogcloud_is_known_by_its_setup() {
    let network = FakeNetwork::start().await;
    is_ogcloud(&network.origin()).await.expect("an OgCloud");
    has_dashboard(&network.origin()).await.expect("a dashboard");
    assert_eq!(network.asked(), ["/api/v1/setup", "/"]);
}

#[tokio::test]
async fn another_website_is_no_network() {
    let network = FakeNetwork::start().await;
    for status in [200, 302, 404] {
        network.next(Fault::Status(status));
        let greeting = is_ogcloud(&network.origin()).await;
        assert!(
            matches!(greeting, Err(GreetingError::SomethingElse)),
            "{status}: {greeting:?}"
        );
    }
}

#[tokio::test]
async fn nobody_reads_an_answer_that_does_not_end() {
    let network = FakeNetwork::start().await;
    network.next(Fault::Endless);
    let origin = network.origin();
    let greeting = timeout(Duration::from_secs(5), is_ogcloud(&origin)).await;
    assert!(
        matches!(greeting, Ok(Err(GreetingError::SomethingElse))),
        "{greeting:?}"
    );
}

#[tokio::test]
async fn a_network_in_trouble_says_what_it_answered() {
    let network = FakeNetwork::start().await;
    network.next(Fault::Status(503));
    let greeting = is_ogcloud(&network.origin()).await;
    assert!(
        matches!(greeting, Err(GreetingError::Failed { path: "/api/v1/setup", status }) if status == 503)
    );
    network.next(Fault::Status(502));
    let dashboard = has_dashboard(&network.origin()).await;
    assert!(matches!(dashboard, Err(GreetingError::Failed { path: "/", status }) if status == 502));
}

#[tokio::test]
async fn an_address_nobody_answers_at_is_unreachable() {
    let network = FakeNetwork::start().await;
    let origin = network.origin();
    network.stop().await;
    let greeting = is_ogcloud(&origin).await;
    assert!(matches!(
        greeting,
        Err(GreetingError::Unreachable {
            path: "/api/v1/setup",
            ..
        })
    ));
}
