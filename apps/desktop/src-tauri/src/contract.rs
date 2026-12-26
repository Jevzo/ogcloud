//! What the app reads of the API's answers; `mise run gen:desktop-api` cuts it out of contracts/openapi/openapi.yaml.

typify::import_types!(schema = "contract.gen.json", derives = [PartialEq]);
