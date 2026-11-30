# Pipeline workflow and messaging.
#
# State machine "<name>-pipeline" (STANDARD): create a transient, tagged EMR cluster (Hadoop +
# Spark) -> Hadoop normalization step -> Spark graph step -> terminate the cluster. Every
# failure path also terminates the cluster, and the whole execution has a hard timeout, so no
# cluster outlives a run (plus EMR auto-termination on idle as a second bound).
# The Spark step runs Apache's Scala 2.13 Spark distribution (installed at spark213_install_dir
# by the modules/emr bootstrap) on EMR's YARN, not EMR's Scala 2.12 Spark: the job jar is Scala 3
# compiled against Spark _2.13. s3:// paths are served by S3A (spark213_properties_file).
# Capacity is fixed here, not taken from execution input: primary 1 + core emr_core_count
# on-demand, optional spot task fleet, managed scaling ceiling emr_max_instances in total.
#
# Messaging: EventBridge sends every terminal execution status of this state machine to the
# pipeline-events SQS queue (durable run evidence for run-pipeline.sh and incident diagnosis);
# undeliverable events go to the DLQ. SQS/EventBridge are not used by application code; this
# is their only use.

variable "name" {
  type = string
}

variable "env" {
  type = string
}

variable "owner" {
  type = string
}

variable "region" {
  type = string
}

variable "account_id" {
  type = string
}

variable "names" {
  type = map(string)
}

variable "logs_key_arn" {
  type = string
}

variable "log_retention_days" {
  type = number
}

variable "state_machine_role_arn" {
  type = string
}

variable "emr_service_role_name" {
  type = string
}

variable "emr_instance_profile_name" {
  type = string
}

variable "emr_security_configuration" {
  type = string
}

variable "emr_bootstrap_path" {
  type = string
}

variable "emr_log_uri" {
  type = string
}

variable "emr_subnet_ids" {
  type = list(string)
}

variable "emr_primary_sg_id" {
  type = string
}

variable "emr_core_sg_id" {
  type = string
}

variable "emr_service_sg_id" {
  type = string
}

variable "emr_release_label" {
  type = string
}

variable "emr_primary_instance_type" {
  type = string
}

variable "emr_core_instance_type" {
  type = string
}

variable "emr_core_count" {
  type = number
}

variable "emr_task_spot_count" {
  type = number
}

variable "emr_max_instances" {
  type = number
}

variable "artifacts_bucket" {
  type        = string
  description = "Artifacts bucket; step jars must live under s3://<artifacts_bucket>/jars/."
}

variable "hadoop_main_class" {
  type        = string
  description = "Expected manifest Main-Class of the Hadoop step jar (documentation pin; not passed as MainClass, not taken from execution input)."
  validation {
    condition     = var.hadoop_main_class == "" || can(regex("^[A-Za-z_][A-Za-z0-9_.$]*$", var.hadoop_main_class))
    error_message = "hadoop_main_class must be empty or a JVM class name."
  }
}

variable "spark_main_class" {
  type        = string
  description = "Pinned main class of the Spark step (not taken from execution input)."
  validation {
    # Interpolated into a States.Array intrinsic; a quote or space would break or widen it.
    condition     = can(regex("^[A-Za-z_][A-Za-z0-9_.$]*$", var.spark_main_class))
    error_message = "spark_main_class must be a JVM class name."
  }
}

variable "spark213_install_dir" {
  type        = string
  description = "SPARK_HOME of the Scala 2.13 distribution on the cluster nodes (modules/emr output)."
  validation {
    # Interpolated into a States.Array intrinsic; a quote or space would break or widen it.
    condition     = can(regex("^/[A-Za-z0-9._/-]+$", var.spark213_install_dir))
    error_message = "spark213_install_dir must be an absolute path of safe characters."
  }
}

variable "spark213_properties_file" {
  type        = string
  description = "Properties file written by the bootstrap and passed to spark-submit (modules/emr output)."
  validation {
    condition     = can(regex("^/[A-Za-z0-9._/-]+$", var.spark213_properties_file))
    error_message = "spark213_properties_file must be an absolute path of safe characters."
  }
}

data "aws_partition" "current" {}

variable "emr_idle_timeout_seconds" {
  type = number
}

variable "pipeline_timeout_seconds" {
  type = number
}

locals {
  scaled_units       = var.emr_max_instances - 1 # managed-scaling units exclude the primary node
  hadoop_jar_pattern = "s3://${var.artifacts_bucket}/jars/*/scholarchain-hadoop-job.jar"
  spark_jar_pattern  = "s3://${var.artifacts_bucket}/jars/*/scholarchain-spark-job.jar"
  # SparkGraph command line. command-runner.jar executes it without a shell: `env` sets the
  # Hadoop/YARN configuration directory (EMR's, for the ResourceManager and HDFS) and SPARK_HOME,
  # then runs the Scala 2.13 spark-submit in YARN cluster mode. Only $.spark.jar, hadoopOut, out
  # and runLabel come from execution input, each as one separate argument.
  spark_submit_prefix = join(", ", [for a in [
    "env",
    "HADOOP_CONF_DIR=/etc/hadoop/conf",
    "YARN_CONF_DIR=/etc/hadoop/conf",
    "SPARK_HOME=${var.spark213_install_dir}",
    "SPARK_CONF_DIR=${var.spark213_install_dir}/conf",
    "${var.spark213_install_dir}/bin/spark-submit",
    "--master", "yarn",
    "--deploy-mode", "cluster",
    "--properties-file", var.spark213_properties_file,
    "--class", var.spark_main_class,
  ] : "'${a}'"])
  tags = [
    { Key = "project", Value = "scholarchain" },
    { Key = "env", Value = var.env },
    { Key = "owner", Value = var.owner },
    { Key = "for-use-with-amazon-emr-managed-policies", Value = "true" },
  ]

  cluster = {
    "Name.$"              = "States.Format('${var.name}-pipeline-{}', $.runLabel)"
    ReleaseLabel          = var.emr_release_label
    Applications          = [{ Name = "Hadoop" }, { Name = "Spark" }]
    ServiceRole           = var.emr_service_role_name
    JobFlowRole           = var.emr_instance_profile_name
    SecurityConfiguration = var.emr_security_configuration
    LogUri                = var.emr_log_uri
    VisibleToAllUsers     = true
    StepConcurrencyLevel  = 1
    AutoTerminationPolicy = { IdleTimeout = var.emr_idle_timeout_seconds }
    BootstrapActions = [{
      Name                  = "node-setup-spark213"
      ScriptBootstrapAction = { Path = var.emr_bootstrap_path, Args = [] }
    }]
    Instances = {
      Ec2SubnetIds                  = var.emr_subnet_ids
      EmrManagedMasterSecurityGroup = var.emr_primary_sg_id
      EmrManagedSlaveSecurityGroup  = var.emr_core_sg_id
      ServiceAccessSecurityGroup    = var.emr_service_sg_id
      KeepJobFlowAliveWhenNoSteps   = true
      TerminationProtected          = false
      # The TASK fleet is included only when emr_task_spot_count > 0: EMR rejects a fleet whose
      # TargetOnDemandCapacity and TargetSpotCapacity are both 0 (ValidationException).
      InstanceFleets = concat([
        {
          Name                   = "primary"
          InstanceFleetType      = "MASTER"
          TargetOnDemandCapacity = 1
          InstanceTypeConfigs    = [{ InstanceType = var.emr_primary_instance_type }]
        },
        {
          Name                   = "core"
          InstanceFleetType      = "CORE"
          TargetOnDemandCapacity = var.emr_core_count
          InstanceTypeConfigs    = [{ InstanceType = var.emr_core_instance_type, WeightedCapacity = 1 }]
        },
        ], var.emr_task_spot_count > 0 ? [{
          Name                   = "task"
          InstanceFleetType      = "TASK"
          TargetOnDemandCapacity = 0
          TargetSpotCapacity     = var.emr_task_spot_count
          InstanceTypeConfigs    = [{ InstanceType = var.emr_core_instance_type, WeightedCapacity = 1 }]
          LaunchSpecifications = {
            SpotSpecification = {
              TimeoutDurationMinutes = 10
              TimeoutAction          = "SWITCH_TO_ON_DEMAND"
              AllocationStrategy     = "PRICE_CAPACITY_OPTIMIZED"
            }
          }
      }] : [])
    }
    ManagedScalingPolicy = {
      ComputeLimits = {
        UnitType                     = "InstanceFleetUnits"
        MinimumCapacityUnits         = var.emr_core_count
        MaximumCapacityUnits         = local.scaled_units
        MaximumOnDemandCapacityUnits = var.emr_task_spot_count > 0 ? var.emr_core_count : local.scaled_units
        MaximumCoreCapacityUnits     = var.emr_core_count
      }
    }
    Tags = local.tags
  }

  terminate = {
    Type       = "Task"
    Resource   = "arn:${data.aws_partition.current.partition}:states:::elasticmapreduce:terminateCluster.sync"
    Parameters = { "ClusterId.$" = "$.cluster.ClusterId" }
    ResultPath = null
  }

  definition = {
    Comment        = "${var.name} bounded pipeline: transient EMR, Hadoop then Spark, always terminate"
    TimeoutSeconds = var.pipeline_timeout_seconds
    StartAt        = "ValidateInput"
    States = {
      # Review m5: step jars come from execution input, so they are bounded here to the
      # artifacts bucket jars/ prefix and the two known jar names. Main classes and the Spark
      # submit command line are pinned in this definition, not taken from input. Anything else
      # fails before a cluster exists. runLabel is passed to the Spark step as --run-label;
      # CollaborationJob refuses a label outside ^[a-z0-9][a-z0-9-]{0,63}$ (run-pipeline.sh
      # validates it before starting the execution).
      ValidateInput = {
        Type = "Choice"
        Choices = [{
          And = [
            { Variable = "$.hadoop.jar", IsPresent = true },
            { Variable = "$.hadoop.jar", StringMatches = local.hadoop_jar_pattern },
            { Variable = "$.hadoop.args", IsPresent = true },
            { Variable = "$.spark.jar", IsPresent = true },
            { Variable = "$.spark.jar", StringMatches = local.spark_jar_pattern },
            { Variable = "$.spark.hadoopOut", IsPresent = true },
            { Variable = "$.spark.hadoopOut", IsString = true },
            { Variable = "$.spark.out", IsPresent = true },
            { Variable = "$.spark.out", IsString = true },
            { Variable = "$.runLabel", IsPresent = true },
            { Variable = "$.runLabel", IsString = true },
          ]
          Next = "CreateCluster"
        }]
        Default = "RejectInput"
      }
      RejectInput = { Type = "Fail", Error = "InvalidPipelineInput", Cause = "Step jars must be s3://<artifacts>/jars/<sha>/scholarchain-{hadoop,spark}-job.jar; runLabel, spark.hadoopOut and spark.out must be strings" }
      CreateCluster = {
        Type           = "Task"
        Resource       = "arn:${data.aws_partition.current.partition}:states:::elasticmapreduce:createCluster.sync"
        Parameters     = local.cluster
        ResultSelector = { "ClusterId.$" = "$.ClusterId" }
        ResultPath     = "$.cluster"
        Next           = "HadoopNormalize"
        Catch          = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "PipelineFailed" }]
      }
      HadoopNormalize = {
        Type     = "Task"
        Resource = "arn:${data.aws_partition.current.partition}:states:::elasticmapreduce:addStep.sync"
        Parameters = {
          "ClusterId.$" = "$.cluster.ClusterId"
          Step = {
            Name            = "hadoop-normalize"
            ActionOnFailure = "CONTINUE"
            # No MainClass: EMR runs `hadoop jar <jar> [MainClass] <args>`, and the hadoop job
            # jar's manifest Main-Class (scholarchain.hadoop.EmrPipeline, pinned and verified by
            # checkEntrypoints in sbt check) is what runs. Passing MainClass as well would make
            # hadoop jar hand the class name to EmrPipeline as its first program argument
            # (sample-1f-f646d3a55545: "unknown argument"). var.hadoop_main_class only documents
            # and pins that expected entrypoint (stack output; run-pipeline.sh checks it).
            HadoopJarStep = { "Jar.$" = "$.hadoop.jar", "Args.$" = "$.hadoop.args" }
          }
        }
        ResultPath = null
        Next       = "SparkGraph"
        Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "TerminateAfterFailure" }]
      }
      SparkGraph = {
        Type     = "Task"
        Resource = "arn:${data.aws_partition.current.partition}:states:::elasticmapreduce:addStep.sync"
        Parameters = {
          "ClusterId.$" = "$.cluster.ClusterId"
          Step = {
            Name            = "spark-graph"
            ActionOnFailure = "CONTINUE"
            HadoopJarStep = {
              Jar      = "command-runner.jar"
              "Args.$" = "States.Array(${local.spark_submit_prefix}, $.spark.jar, '--hadoop', $.spark.hadoopOut, '--out', $.spark.out, '--run-label', $.runLabel)"
            }
          }
        }
        ResultPath = null
        Next       = "TerminateCluster"
        Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "TerminateAfterFailure" }]
      }
      TerminateCluster      = merge(local.terminate, { Next = "PipelineSucceeded" })
      TerminateAfterFailure = merge(local.terminate, { Next = "PipelineFailed" })
      PipelineSucceeded     = { Type = "Succeed" }
      PipelineFailed        = { Type = "Fail", Error = "PipelineFailed", Cause = "A pipeline state failed; see execution history and EMR step logs" }
    }
  }
}

resource "aws_cloudwatch_log_group" "state_machine" {
  name              = var.names.state_machine_logs
  retention_in_days = var.log_retention_days
  kms_key_id        = var.logs_key_arn
}

resource "aws_sfn_state_machine" "pipeline" {
  name       = var.names.state_machine
  role_arn   = var.state_machine_role_arn
  type       = "STANDARD"
  definition = jsonencode(local.definition)

  logging_configuration {
    log_destination        = "${aws_cloudwatch_log_group.state_machine.arn}:*"
    include_execution_data = false
    level                  = "ERROR"
  }

  tracing_configuration {
    enabled = false
  }

  lifecycle {
    precondition {
      condition     = var.emr_core_count + var.emr_task_spot_count <= var.emr_max_instances - 1
      error_message = "primary + core + spot task nodes at start must not exceed emr_max_instances."
    }
  }
}

# ---------------------------------------------------------------- messaging

resource "aws_sqs_queue" "dlq" {
  name                              = "${var.name}-pipeline-events-dlq"
  message_retention_seconds         = 1209600
  kms_master_key_id                 = var.logs_key_arn
  kms_data_key_reuse_period_seconds = 3600
}

resource "aws_sqs_queue" "events" {
  name                              = "${var.name}-pipeline-events"
  message_retention_seconds         = 1209600
  visibility_timeout_seconds        = 60
  kms_master_key_id                 = var.logs_key_arn
  kms_data_key_reuse_period_seconds = 3600
  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dlq.arn
    maxReceiveCount     = 5
  })
}

resource "aws_cloudwatch_event_rule" "pipeline_status" {
  name        = "${var.name}-pipeline-status"
  description = "Terminal statuses of the ${var.name} pipeline state machine"
  event_pattern = jsonencode({
    source        = ["aws.states"]
    "detail-type" = ["Step Functions Execution Status Change"]
    detail = {
      stateMachineArn = [aws_sfn_state_machine.pipeline.arn]
      status          = ["SUCCEEDED", "FAILED", "TIMED_OUT", "ABORTED"]
    }
  })
}

resource "aws_cloudwatch_event_target" "pipeline_status" {
  rule = aws_cloudwatch_event_rule.pipeline_status.name
  arn  = aws_sqs_queue.events.arn
  dead_letter_config {
    arn = aws_sqs_queue.dlq.arn
  }
  retry_policy {
    maximum_event_age_in_seconds = 86400
    maximum_retry_attempts       = 10
  }
}

resource "aws_sqs_queue_policy" "events" {
  for_each  = { events = aws_sqs_queue.events, dlq = aws_sqs_queue.dlq }
  queue_url = each.value.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "EventBridgePipelineStatus"
      Effect    = "Allow"
      Principal = { Service = "events.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Resource  = each.value.arn
      Condition = { ArnEquals = { "aws:SourceArn" = aws_cloudwatch_event_rule.pipeline_status.arn } }
    }]
  })
}

output "state_machine_arn" {
  value = aws_sfn_state_machine.pipeline.arn
}

output "queue_url" {
  value = aws_sqs_queue.events.id
}

output "queue_names" {
  value = { events = aws_sqs_queue.events.name, dlq = aws_sqs_queue.dlq.name }
}
