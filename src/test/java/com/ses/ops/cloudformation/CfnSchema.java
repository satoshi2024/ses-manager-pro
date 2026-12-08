package com.ses.ops.cloudformation;

import java.util.Map;
import java.util.Set;

/**
 * この製品の template が使う resource の種類と、{@code Fn::GetAtt} で読む属性・使う property の一覧。AWS の公開の定義を写した物では
 * なく、template に書いた物を1つずつ書き出した許可表（書き間違いと、審査していない種類の追加を止める。実 AWS の証拠ではない）。
 * 内側の property は {@link CfnNestedSchema}。
 */
final class CfnSchema {

    /** 種類 → {@code Fn::GetAtt} で読んでよい属性。 */
    private static final Map<String, Set<String>> ATTRIBUTES = Map.ofEntries(
            Map.entry("AWS::EC2::EIP", Set.of("AllocationId")),
            Map.entry("AWS::EC2::SecurityGroup", Set.of("GroupId")),
            Map.entry("AWS::EC2::Subnet", Set.of("CidrBlock")),
            Map.entry("AWS::ECR::Repository", Set.of("Arn", "RepositoryUri")),
            Map.entry("AWS::ECS::Cluster", Set.of("Arn")),
            Map.entry("AWS::ECS::Service", Set.of("Name")),
            Map.entry("AWS::EFS::AccessPoint", Set.of("Arn")),
            Map.entry("AWS::EFS::FileSystem", Set.of("Arn")),
            Map.entry("AWS::ElasticLoadBalancingV2::LoadBalancer", Set.of("DNSName", "LoadBalancerFullName")),
            Map.entry("AWS::ElasticLoadBalancingV2::TargetGroup", Set.of("TargetGroupFullName")),
            Map.entry("AWS::IAM::Role", Set.of("Arn")),
            Map.entry("AWS::KMS::Key", Set.of("Arn")),
            Map.entry("AWS::Logs::LogGroup", Set.of("Arn")),
            Map.entry("AWS::RDS::DBInstance", Set.of("Endpoint.Address", "MasterUserSecret.SecretArn")),
            Map.entry("AWS::WAFv2::IPSet", Set.of("Arn")),
            Map.entry("AWS::WAFv2::WebACL", Set.of("Arn")));

    /** 種類 → 書いてよい property（1 段目）。 */
    private static final Map<String, Set<String>> PROPERTIES = Map.ofEntries(
            Map.entry("AWS::Backup::BackupPlan", Set.of("BackupPlan")),
            Map.entry("AWS::Backup::BackupSelection", Set.of("BackupPlanId", "BackupSelection")),
            Map.entry("AWS::Backup::BackupVault", Set.of("BackupVaultName", "EncryptionKeyArn")),
            Map.entry("AWS::CloudWatch::Alarm", Set.of("AlarmName", "AlarmDescription", "ActionsEnabled", "Namespace", "MetricName",
                    "Dimensions", "Statistic", "Metrics", "Period", "EvaluationPeriods", "Threshold", "ComparisonOperator",
                    "TreatMissingData", "AlarmActions")),
            Map.entry("AWS::EC2::EIP", Set.of("Domain")),
            Map.entry("AWS::EC2::InternetGateway", Set.of("Tags")),
            Map.entry("AWS::EC2::NatGateway", Set.of("AllocationId", "SubnetId", "Tags")),
            Map.entry("AWS::EC2::Route", Set.of("RouteTableId", "DestinationCidrBlock", "GatewayId", "NatGatewayId")),
            Map.entry("AWS::EC2::RouteTable", Set.of("VpcId", "Tags")),
            Map.entry("AWS::EC2::SecurityGroup", Set.of("GroupDescription", "VpcId", "SecurityGroupIngress", "SecurityGroupEgress")),
            Map.entry("AWS::EC2::SecurityGroupEgress", Set.of("GroupId", "IpProtocol", "FromPort", "ToPort",
                    "DestinationSecurityGroupId", "Description")),
            Map.entry("AWS::EC2::SecurityGroupIngress", Set.of("GroupId", "IpProtocol", "FromPort", "ToPort",
                    "SourceSecurityGroupId", "Description")),
            Map.entry("AWS::EC2::Subnet", Set.of("VpcId", "AvailabilityZone", "CidrBlock", "MapPublicIpOnLaunch", "Tags")),
            Map.entry("AWS::EC2::SubnetRouteTableAssociation", Set.of("RouteTableId", "SubnetId")),
            Map.entry("AWS::EC2::VPC", Set.of("CidrBlock", "EnableDnsSupport", "EnableDnsHostnames", "Tags")),
            Map.entry("AWS::EC2::VPCEndpoint", Set.of("VpcEndpointType", "VpcId", "ServiceName", "RouteTableIds")),
            Map.entry("AWS::EC2::VPCGatewayAttachment", Set.of("VpcId", "InternetGatewayId")),
            Map.entry("AWS::ECR::Repository", Set.of("RepositoryName", "ImageTagMutability", "ImageScanningConfiguration",
                    "EncryptionConfiguration")),
            Map.entry("AWS::ECS::Cluster", Set.of("ClusterName")),
            Map.entry("AWS::ECS::Service", Set.of("Cluster", "TaskDefinition", "LaunchType", "PlatformVersion", "DesiredCount",
                    "AvailabilityZoneRebalancing", "DeploymentConfiguration", "HealthCheckGracePeriodSeconds", "EnableExecuteCommand",
                    "PropagateTags", "NetworkConfiguration", "LoadBalancers", "ForceNewDeployment")),
            Map.entry("AWS::ECS::TaskDefinition", Set.of("Family", "NetworkMode", "RequiresCompatibilities", "RuntimePlatform", "Cpu",
                    "Memory", "ExecutionRoleArn", "TaskRoleArn", "ContainerDefinitions", "Volumes")),
            Map.entry("AWS::EFS::AccessPoint", Set.of("FileSystemId", "PosixUser", "RootDirectory")),
            Map.entry("AWS::EFS::FileSystem", Set.of("Encrypted", "KmsKeyId", "PerformanceMode", "ThroughputMode", "BackupPolicy",
                    "FileSystemTags", "FileSystemPolicy")),
            Map.entry("AWS::EFS::MountTarget", Set.of("FileSystemId", "SubnetId", "SecurityGroups")),
            Map.entry("AWS::ElasticLoadBalancingV2::Listener", Set.of("LoadBalancerArn", "Port", "Protocol", "SslPolicy", "Certificates",
                    "DefaultActions")),
            Map.entry("AWS::ElasticLoadBalancingV2::ListenerRule", Set.of("ListenerArn", "Priority", "Conditions", "Actions")),
            Map.entry("AWS::ElasticLoadBalancingV2::LoadBalancer", Set.of("Type", "Scheme", "IpAddressType", "SecurityGroups", "Subnets",
                    "LoadBalancerAttributes")),
            Map.entry("AWS::ElasticLoadBalancingV2::TargetGroup", Set.of("TargetType", "Protocol", "Port", "VpcId", "HealthCheckEnabled",
                    "HealthCheckProtocol", "HealthCheckPath", "HealthCheckIntervalSeconds", "HealthCheckTimeoutSeconds",
                    "HealthyThresholdCount", "UnhealthyThresholdCount", "Matcher", "TargetGroupAttributes")),
            Map.entry("AWS::Events::Rule", Set.of("Description", "EventPattern", "State", "Targets")),
            Map.entry("AWS::IAM::Policy", Set.of("PolicyName", "Roles", "PolicyDocument")),
            Map.entry("AWS::IAM::Role", Set.of("Description", "AssumeRolePolicyDocument", "Policies", "ManagedPolicyArns")),
            Map.entry("AWS::KMS::Alias", Set.of("AliasName", "TargetKeyId")),
            Map.entry("AWS::KMS::Key", Set.of("Description", "EnableKeyRotation", "PendingWindowInDays", "KeyPolicy")),
            Map.entry("AWS::Logs::LogGroup", Set.of("LogGroupName", "RetentionInDays")),
            Map.entry("AWS::Logs::MetricFilter", Set.of("LogGroupName", "FilterPattern", "MetricTransformations")),
            Map.entry("AWS::RDS::DBInstance", Set.of("DBInstanceIdentifier", "Engine", "EngineVersion", "AutoMinorVersionUpgrade",
                    "AllowMajorVersionUpgrade", "DBInstanceClass", "AllocatedStorage", "MaxAllocatedStorage", "StorageType",
                    "StorageEncrypted", "KmsKeyId", "MultiAZ", "PubliclyAccessible", "Port", "DBSubnetGroupName", "VPCSecurityGroups",
                    "DBParameterGroupName", "MasterUsername", "ManageMasterUserPassword", "MasterUserSecret", "CACertificateIdentifier",
                    "BackupRetentionPeriod", "PreferredBackupWindow", "PreferredMaintenanceWindow", "CopyTagsToSnapshot",
                    "DeleteAutomatedBackups", "DeletionProtection", "EnableCloudwatchLogsExports", "EnablePerformanceInsights", "Tags")),
            Map.entry("AWS::RDS::DBParameterGroup", Set.of("Description", "Family", "Parameters")),
            Map.entry("AWS::RDS::DBSubnetGroup", Set.of("DBSubnetGroupDescription", "SubnetIds")),
            Map.entry("AWS::RDS::EventSubscription", Set.of("SnsTopicArn", "SourceType", "SourceIds", "EventCategories", "Enabled")),
            Map.entry("AWS::SNS::Subscription", Set.of("TopicArn", "Protocol", "Endpoint")),
            Map.entry("AWS::SNS::Topic", Set.of("TopicName", "KmsMasterKeyId")),
            Map.entry("AWS::SNS::TopicPolicy", Set.of("Topics", "PolicyDocument")),
            Map.entry("AWS::SSM::Parameter", Set.of("Name", "Type", "Value", "Description")),
            Map.entry("AWS::SecretsManager::Secret", Set.of("Name", "Description", "KmsKeyId", "GenerateSecretString", "SecretString")),
            Map.entry("AWS::WAFv2::IPSet", Set.of("Scope", "IPAddressVersion", "Addresses")),
            Map.entry("AWS::WAFv2::LoggingConfiguration", Set.of("ResourceArn", "LogDestinationConfigs", "RedactedFields", "LoggingFilter")),
            Map.entry("AWS::WAFv2::WebACL", Set.of("Scope", "DefaultAction", "VisibilityConfig", "Rules")),
            Map.entry("AWS::WAFv2::WebACLAssociation", Set.of("ResourceArn", "WebACLArn")));

    private CfnSchema() {
    }

    static boolean knownType(String type) {
        return PROPERTIES.containsKey(type);
    }

    static Set<String> types() {
        return PROPERTIES.keySet();
    }

    static Set<String> properties(String type) {
        return PROPERTIES.getOrDefault(type, Set.of());
    }

    /** 内側の property の書き間違い。 */
    static java.util.List<String> nestedProblems(String type, Map<String, Object> properties) {
        return CfnNestedSchema.problems(type, properties);
    }

    static boolean hasAttribute(String type, String attribute) {
        return ATTRIBUTES.getOrDefault(type, Set.of()).contains(attribute);
    }
}
