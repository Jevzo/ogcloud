output "user_data" {
  description = "The box's cloud-init; it holds no secret, since the box makes its own keys."
  value       = local.user_data
}
