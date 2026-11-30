# Network: VPC across az_count AZs with three subnet tiers.
#   public: ALB (only when internet-facing) and NAT gateways. No auto-assigned public IPs.
#   app:    ECS tasks and transient EMR clusters. Egress through NAT (nat_mode) or endpoints.
#   data:   Neptune and optional OpenSearch. No internet route at all.
# Gateway endpoints (S3, DynamoDB) are free and always created. Interface endpoints
# are optional (hourly cost per AZ). Security groups are chained by service role.

variable "name" {
  type = string
}

variable "region" {
  type = string
}

variable "vpc_cidr" {
  type = string
}

variable "az_count" {
  type = number
}

variable "nat_mode" {
  type = string
}

variable "enable_interface_endpoints" {
  type = bool
}

variable "enable_flow_logs" {
  type = bool
}

variable "logs_key_arn" {
  type = string
}

variable "log_retention_days" {
  type = number
}

variable "alb_internal" {
  type = bool
}

variable "alb_ingress_cidrs" {
  type = list(string)
}

variable "alb_listener_port" {
  type = number
}

data "aws_availability_zones" "available" {
  state = "available"
}

data "aws_caller_identity" "current" {}

data "aws_partition" "current" {}

locals {
  azs       = slice(data.aws_availability_zones.available.names, 0, var.az_count)
  nat_count = var.nat_mode == "none" ? 0 : (var.nat_mode == "single" ? 1 : var.az_count)
  # Tag required by the AWS managed policy AmazonEMRServicePolicy_v2 on subnets and SGs EMR uses.
  emr_tag   = { "for-use-with-amazon-emr-managed-policies" = "true" }
  alb_cidrs = length(var.alb_ingress_cidrs) > 0 ? var.alb_ingress_cidrs : [var.vpc_cidr]
  interface_services = var.enable_interface_endpoints ? toset([
    "ecr.api", "ecr.dkr", "logs", "secretsmanager", "sts", "elasticmapreduce", "monitoring"
  ]) : toset([])
}

resource "aws_vpc" "main" {
  cidr_block           = var.vpc_cidr
  enable_dns_support   = true
  enable_dns_hostnames = true
  tags                 = { Name = var.name }
}

# The default security group is left with no rules so nothing can use it by accident.
resource "aws_default_security_group" "default" {
  vpc_id = aws_vpc.main.id
  tags   = { Name = "${var.name}-default-unused" }
}

resource "aws_subnet" "public" {
  count                   = var.az_count
  vpc_id                  = aws_vpc.main.id
  availability_zone       = local.azs[count.index]
  cidr_block              = cidrsubnet(var.vpc_cidr, 4, count.index)
  map_public_ip_on_launch = false
  tags                    = { Name = "${var.name}-public-${local.azs[count.index]}", tier = "public" }
}

resource "aws_subnet" "app" {
  count             = var.az_count
  vpc_id            = aws_vpc.main.id
  availability_zone = local.azs[count.index]
  cidr_block        = cidrsubnet(var.vpc_cidr, 4, count.index + 4)
  tags              = merge(local.emr_tag, { Name = "${var.name}-app-${local.azs[count.index]}", tier = "app" })
}

resource "aws_subnet" "data" {
  count             = var.az_count
  vpc_id            = aws_vpc.main.id
  availability_zone = local.azs[count.index]
  cidr_block        = cidrsubnet(var.vpc_cidr, 4, count.index + 8)
  tags              = { Name = "${var.name}-data-${local.azs[count.index]}", tier = "data" }
}

resource "aws_internet_gateway" "main" {
  vpc_id = aws_vpc.main.id
  tags   = { Name = var.name }
}

resource "aws_eip" "nat" {
  count  = local.nat_count
  domain = "vpc"
  tags   = { Name = "${var.name}-nat-${count.index}" }
}

resource "aws_nat_gateway" "main" {
  count         = local.nat_count
  allocation_id = aws_eip.nat[count.index].id
  subnet_id     = aws_subnet.public[count.index].id
  tags          = { Name = "${var.name}-nat-${count.index}" }
  depends_on    = [aws_internet_gateway.main]
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.main.id
  tags   = { Name = "${var.name}-public" }
}

resource "aws_route" "public_internet" {
  route_table_id         = aws_route_table.public.id
  destination_cidr_block = "0.0.0.0/0"
  gateway_id             = aws_internet_gateway.main.id
}

resource "aws_route_table_association" "public" {
  count          = var.az_count
  subnet_id      = aws_subnet.public[count.index].id
  route_table_id = aws_route_table.public.id
}

resource "aws_route_table" "app" {
  count  = var.az_count
  vpc_id = aws_vpc.main.id
  tags   = { Name = "${var.name}-app-${local.azs[count.index]}" }
}

resource "aws_route" "app_nat" {
  count                  = local.nat_count > 0 ? var.az_count : 0
  route_table_id         = aws_route_table.app[count.index].id
  destination_cidr_block = "0.0.0.0/0"
  nat_gateway_id         = aws_nat_gateway.main[min(count.index, local.nat_count - 1)].id
}

resource "aws_route_table_association" "app" {
  count          = var.az_count
  subnet_id      = aws_subnet.app[count.index].id
  route_table_id = aws_route_table.app[count.index].id
}

resource "aws_route_table" "data" {
  vpc_id = aws_vpc.main.id
  tags   = { Name = "${var.name}-data" }
}

resource "aws_route_table_association" "data" {
  count          = var.az_count
  subnet_id      = aws_subnet.data[count.index].id
  route_table_id = aws_route_table.data.id
}

resource "aws_vpc_endpoint" "gateway" {
  for_each          = toset(["s3", "dynamodb"])
  vpc_id            = aws_vpc.main.id
  service_name      = "com.amazonaws.${var.region}.${each.value}"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = concat(aws_route_table.app[*].id, [aws_route_table.data.id])
  tags              = { Name = "${var.name}-${each.value}" }
}

resource "aws_vpc_endpoint" "interface" {
  for_each            = local.interface_services
  vpc_id              = aws_vpc.main.id
  service_name        = "com.amazonaws.${var.region}.${each.value}"
  vpc_endpoint_type   = "Interface"
  private_dns_enabled = true
  subnet_ids          = aws_subnet.app[*].id
  security_group_ids  = [aws_security_group.role["endpoints"].id]
  tags                = { Name = "${var.name}-${each.value}" }
}

# ---------------------------------------------------------------- flow logs

resource "aws_cloudwatch_log_group" "flow" {
  count             = var.enable_flow_logs ? 1 : 0
  name              = "/scholarchain/${var.name}/vpc-flow"
  retention_in_days = var.log_retention_days
  kms_key_id        = var.logs_key_arn
}

resource "aws_iam_role" "flow" {
  count = var.enable_flow_logs ? 1 : 0
  name  = "${var.name}-vpc-flow-logs"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "vpc-flow-logs.amazonaws.com" }
      Action    = "sts:AssumeRole"
      Condition = {
        StringEquals = { "aws:SourceAccount" = data.aws_caller_identity.current.account_id }
        ArnLike      = { "aws:SourceArn" = "arn:${data.aws_partition.current.partition}:ec2:${var.region}:${data.aws_caller_identity.current.account_id}:vpc-flow-log/*" }
      }
    }]
  })
}

resource "aws_iam_role_policy" "flow" {
  count = var.enable_flow_logs ? 1 : 0
  name  = "write-flow-log-group"
  role  = aws_iam_role.flow[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect   = "Allow"
      Action   = ["logs:CreateLogStream", "logs:PutLogEvents", "logs:DescribeLogStreams"]
      Resource = ["${aws_cloudwatch_log_group.flow[0].arn}:*"]
    }]
  })
}

resource "aws_flow_log" "vpc" {
  count           = var.enable_flow_logs ? 1 : 0
  vpc_id          = aws_vpc.main.id
  traffic_type    = "REJECT"
  log_destination = aws_cloudwatch_log_group.flow[0].arn
  iam_role_arn    = aws_iam_role.flow[0].arn
}

# ---------------------------------------------------------------- security groups (chained by role)

locals {
  roles = {
    alb         = "Application load balancer"
    api         = "ECS api tasks"
    loader      = "ECS loader tasks"
    neptune     = "Neptune cluster"
    opensearch  = "OpenSearch domain (optional)"
    endpoints   = "Interface VPC endpoints"
    emr_primary = "EMR primary (rules managed by EMR)"
    emr_core    = "EMR core and task (rules managed by EMR)"
    emr_service = "EMR service access (rules managed by EMR)"
  }
}

# No inline rules: EMR adds its own rules to the emr_* groups, and standalone rule
# resources below keep Terraform from removing them. revoke_rules_on_delete lets
# cleanup delete groups EMR has cross-referenced.
resource "aws_security_group" "role" {
  for_each               = local.roles
  name                   = "${var.name}-${replace(each.key, "_", "-")}"
  description            = each.value
  vpc_id                 = aws_vpc.main.id
  revoke_rules_on_delete = true
  tags                   = merge(startswith(each.key, "emr_") ? local.emr_tag : {}, { Name = "${var.name}-${each.key}" })
}

locals {
  sg = { for k, v in aws_security_group.role : k => v.id }

  # from -> to on port: one ingress rule on "to" and one egress rule on "from".
  chains = {
    alb_to_api           = { from = "alb", to = "api", port = 8080 }
    api_to_neptune       = { from = "api", to = "neptune", port = 8182 }
    loader_to_neptune    = { from = "loader", to = "neptune", port = 8182 }
    api_to_opensearch    = { from = "api", to = "opensearch", port = 443 }
    api_to_endpoints     = { from = "api", to = "endpoints", port = 443 }
    loader_to_endpoints  = { from = "loader", to = "endpoints", port = 443 }
    emr_primary_to_endpt = { from = "emr_primary", to = "endpoints", port = 443 }
    emr_core_to_endpt    = { from = "emr_core", to = "endpoints", port = 443 }
  }
}

resource "aws_vpc_security_group_ingress_rule" "chain" {
  for_each                     = local.chains
  security_group_id            = local.sg[each.value.to]
  referenced_security_group_id = local.sg[each.value.from]
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
  description                  = "${each.value.from} to ${each.value.to}"
}

resource "aws_vpc_security_group_egress_rule" "chain" {
  for_each                     = local.chains
  security_group_id            = local.sg[each.value.from]
  referenced_security_group_id = local.sg[each.value.to]
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
  description                  = "${each.value.from} to ${each.value.to}"
}

resource "aws_vpc_security_group_ingress_rule" "alb_listener" {
  for_each          = toset(local.alb_cidrs)
  security_group_id = local.sg["alb"]
  cidr_ipv4         = each.value
  ip_protocol       = "tcp"
  from_port         = var.alb_listener_port
  to_port           = var.alb_listener_port
  description       = "Approved ingress to the ALB listener"
}

# HTTPS egress to AWS regional APIs (STS, Secrets Manager, S3 Vectors, Bedrock,
# ECR) and the external LLM provider. AWS public endpoints have no fixed CIDR,
# so this is 0.0.0.0/0 on 443 only; S3 and DynamoDB stay on gateway endpoints.
resource "aws_vpc_security_group_egress_rule" "https_out" {
  for_each          = toset(["api", "loader"])
  security_group_id = local.sg[each.value]
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "HTTPS to AWS APIs and the LLM provider"
}

# Neptune bulk loader: the cluster fetches graph/neptune-csv/ from the curated bucket itself, so the
# neptune group needs HTTPS egress to S3. Destination limited to the S3 gateway endpoint prefix
# list (data subnets route S3 through the gateway endpoint); no other egress on this group.
resource "aws_vpc_security_group_egress_rule" "neptune_s3" {
  security_group_id = local.sg["neptune"]
  prefix_list_id    = aws_vpc_endpoint.gateway["s3"].prefix_list_id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "Neptune bulk loader HTTPS to S3 (gateway endpoint prefix list)"
}

# ---------------------------------------------------------------- EMR egress (review M5)
# Terraform removes the AWS default allow-all egress on the emr_* groups, and the cluster
# nodes need outbound paths EMR does not add for groups we supply. Each rule is narrow and
# justified below. Other ingress on these groups stays EMR-managed, except the service-access
# ports (8443, 9443) created below. Whether EMR adds any of these itself is UNVERIFIED;
# duplicates are standalone rules, so Terraform never removes EMR's.

locals {
  emr_node_groups = toset(["emr_primary", "emr_core"])
  # Every (from, to) pair among the two node groups, including each group to itself.
  emr_intra = {
    for pair in setproduct(local.emr_node_groups, local.emr_node_groups) :
    "${pair[0]}_to_${pair[1]}" => { from = pair[0], to = pair[1] }
  }
}

# S3 over the gateway endpoint: raw input, artifacts (jars, bootstrap script), curated output
# and the EMR log URI. HTTPS only, destination limited to the S3 prefix list of this region.
resource "aws_vpc_security_group_egress_rule" "emr_s3" {
  for_each          = local.emr_node_groups
  security_group_id = local.sg[each.value]
  prefix_list_id    = aws_vpc_endpoint.gateway["s3"].prefix_list_id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "${each.value} HTTPS to S3 (gateway endpoint prefix list)"
}

# Intra-cluster: HDFS, YARN, Spark shuffle and executors use many dynamic ports between primary,
# core and task nodes, so all protocols are allowed, but only to the two EMR node groups.
resource "aws_vpc_security_group_egress_rule" "emr_intra" {
  for_each                     = local.emr_intra
  security_group_id            = local.sg[each.value.from]
  referenced_security_group_id = local.sg[each.value.to]
  ip_protocol                  = "-1"
  description                  = "${each.value.from} to ${each.value.to} intra-cluster"
}

# Private-subnet service access: the primary node reaches the EMR service-access group on 9443
# (AWS EMR documentation for clusters in private subnets). The service-access rules EMR needs
# (9443 in from primary, 8443 out to the node groups) are not reliably added by EMR for custom
# managed groups with default egress removed; they are created explicitly below
# (emr_service_*, emr_node_from_service, emr_core_to_service).
resource "aws_vpc_security_group_egress_rule" "emr_primary_to_service" {
  security_group_id            = local.sg["emr_primary"]
  referenced_security_group_id = local.sg["emr_service"]
  ip_protocol                  = "tcp"
  from_port                    = 9443
  to_port                      = 9443
  description                  = "emr_primary to EMR service access"
}

# Service access for clusters in private subnets, per
# https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-man-sec-groups.html
# EMR adds only missing inbound rules, and not all of them for custom managed groups; every
# outbound rule is ours because the default egress is removed. Pre-creating an inbound rule EMR
# would add is harmless: EMR finds it present. All peers are EMR groups, single TCP ports.

# Service access INGRESS 9443 from primary (required 5.30.0 and later). Its absence failed
# createCluster with VALIDATION_ERROR in run sample-1d-7ef88b755cae.
resource "aws_vpc_security_group_ingress_rule" "emr_service_from_primary" {
  security_group_id            = local.sg["emr_service"]
  referenced_security_group_id = local.sg["emr_primary"]
  ip_protocol                  = "tcp"
  from_port                    = 9443
  to_port                      = 9443
  description                  = "emr_primary to EMR service access 9443 (EMR doc emr-man-sec-groups)"
}

# Service access EGRESS 8443 to primary and core/task (required 7.x and earlier).
resource "aws_vpc_security_group_egress_rule" "emr_service_to_node" {
  for_each                     = local.emr_node_groups
  security_group_id            = local.sg["emr_service"]
  referenced_security_group_id = local.sg[each.value]
  ip_protocol                  = "tcp"
  from_port                    = 8443
  to_port                      = 8443
  description                  = "EMR service access to ${each.value} 8443 (EMR doc emr-man-sec-groups)"
}

# Primary and core/task INGRESS 8443 from service access (required 7.x); the matching side of
# emr_service_to_node, created so cluster creation never depends on EMR adding it.
resource "aws_vpc_security_group_ingress_rule" "emr_node_from_service" {
  for_each                     = local.emr_node_groups
  security_group_id            = local.sg[each.value]
  referenced_security_group_id = local.sg["emr_service"]
  ip_protocol                  = "tcp"
  from_port                    = 8443
  to_port                      = 8443
  description                  = "EMR service access to ${each.value} 8443 (EMR doc emr-man-sec-groups)"
}

# Core/task EGRESS 9443 to service access (listed under the core group's outbound rules for 7.x).
resource "aws_vpc_security_group_egress_rule" "emr_core_to_service" {
  security_group_id            = local.sg["emr_core"]
  referenced_security_group_id = local.sg["emr_service"]
  ip_protocol                  = "tcp"
  from_port                    = 9443
  to_port                      = 9443
  description                  = "emr_core to EMR service access 9443 (EMR doc emr-man-sec-groups)"
}

# Service access INGRESS 9443 from core/task: the matching side of emr_core_to_service, so that
# egress rule is effective without depending on EMR adding the inbound rule.
resource "aws_vpc_security_group_ingress_rule" "emr_service_from_core" {
  security_group_id            = local.sg["emr_service"]
  referenced_security_group_id = local.sg["emr_core"]
  ip_protocol                  = "tcp"
  from_port                    = 9443
  to_port                      = 9443
  description                  = "emr_core to EMR service access 9443 (EMR doc emr-man-sec-groups)"
}

# HTTPS through NAT to regional AWS APIs the nodes call (EMR control plane, CloudWatch, KMS,
# STS, EC2 metadata-backed SDK calls). Interface endpoints are off by default and these public
# endpoints have no fixed CIDR, so 0.0.0.0/0 on 443 only. Created only when a NAT path exists.
resource "aws_vpc_security_group_egress_rule" "emr_https_nat" {
  for_each          = local.nat_count > 0 ? local.emr_node_groups : toset([])
  security_group_id = local.sg[each.value]
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "${each.value} HTTPS to regional AWS APIs via NAT"
}

output "vpc_id" {
  value = aws_vpc.main.id
}

output "vpc_cidr" {
  value = aws_vpc.main.cidr_block
}

output "public_subnet_ids" {
  value = aws_subnet.public[*].id
}

output "app_subnet_ids" {
  value = aws_subnet.app[*].id
}

output "data_subnet_ids" {
  value = aws_subnet.data[*].id
}

output "security_group_ids" {
  value = local.sg
}
