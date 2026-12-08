package com.ses.ops.cloudformation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static com.ses.ops.cloudformation.CfnTemplate.asList;
import static com.ses.ops.cloudformation.CfnTemplate.asMap;

/**
 * 内側の property の許可表。種類（または構造）ごとに、書いてよい名前を並べる。{@code 名前=構造} は、その名前の値が構造（か、構造の
 * list）であることを表し、{@code =} の無い名前の値は、文字列・数・真偽・それらの list・関数だけ。AWS の定義の写しではなく、この製品の
 * template に要る物だけの表（綴りの誤りと、審査していない設定の追加を止める）。
 */
final class CfnNestedSchema {

    /** 種類の行は、内側を持つ property だけを書く（他の property は {@link CfnSchema} の 1 段目の表）。 */
    private static final Map<String, Map<String, String>> STRUCTURES = parse("""
            AWS::Backup::BackupPlan  BackupPlan=BackupPlanBody
            BackupPlanBody  BackupPlanName BackupPlanRule=BackupRule
            BackupRule  RuleName TargetBackupVault ScheduleExpression StartWindowMinutes CompletionWindowMinutes Lifecycle=BackupLifecycle
            BackupLifecycle  DeleteAfterDays
            AWS::Backup::BackupSelection  BackupSelection=BackupSelectionBody
            BackupSelectionBody  SelectionName IamRoleArn Resources

            AWS::CloudWatch::Alarm  Dimensions=Dimension Metrics=MetricDataQuery
            Dimension  Name Value
            MetricDataQuery  Id Expression Label ReturnData MetricStat=MetricStat
            MetricStat  Metric=Metric Period Stat
            Metric  Namespace MetricName Dimensions=Dimension
            AWS::Logs::MetricFilter  MetricTransformations=MetricTransformation
            MetricTransformation  MetricNamespace MetricName MetricValue

            AWS::EC2::InternetGateway  Tags=Tag
            AWS::EC2::NatGateway  Tags=Tag
            AWS::EC2::RouteTable  Tags=Tag
            AWS::EC2::Subnet  Tags=Tag
            AWS::EC2::VPC  Tags=Tag
            Tag  Key Value
            AWS::EC2::SecurityGroup  SecurityGroupIngress=IngressRule SecurityGroupEgress=EgressRule
            IngressRule  IpProtocol FromPort ToPort CidrIp SourceSecurityGroupId Description
            EgressRule  IpProtocol FromPort ToPort CidrIp DestinationSecurityGroupId Description

            AWS::ECR::Repository  ImageScanningConfiguration=EcrScan EncryptionConfiguration=EcrEncryption
            EcrScan  ScanOnPush
            EcrEncryption  EncryptionType

            AWS::ECS::Service  DeploymentConfiguration=EcsDeployment ForceNewDeployment=EcsForceNewDeployment LoadBalancers=EcsLoadBalancer NetworkConfiguration=EcsNetwork
            EcsDeployment  MinimumHealthyPercent MaximumPercent DeploymentCircuitBreaker=EcsCircuitBreaker
            EcsCircuitBreaker  Enable Rollback
            EcsForceNewDeployment  EnableForceNewDeployment ForceNewDeploymentNonce
            EcsLoadBalancer  ContainerName ContainerPort TargetGroupArn
            EcsNetwork  AwsvpcConfiguration=EcsAwsvpc
            EcsAwsvpc  AssignPublicIp SecurityGroups Subnets
            AWS::ECS::TaskDefinition  RuntimePlatform=EcsRuntimePlatform ContainerDefinitions=EcsContainer Volumes=EcsVolume
            EcsRuntimePlatform  CpuArchitecture OperatingSystemFamily
            EcsContainer  Name Image Essential Cpu Memory StopTimeout ReadonlyRootFilesystem Command LinuxParameters=EcsLinuxParameters PortMappings=EcsPortMapping Environment=EcsKeyValue Secrets=EcsSecret MountPoints=EcsMountPoint LogConfiguration=EcsLog HealthCheck=EcsHealthCheck RestartPolicy=EcsRestartPolicy
            EcsLinuxParameters  InitProcessEnabled
            EcsPortMapping  ContainerPort Protocol
            EcsKeyValue  Name Value
            EcsSecret  Name ValueFrom
            EcsMountPoint  SourceVolume ContainerPath ReadOnly
            EcsLog  LogDriver Options=EcsLogOptions
            EcsLogOptions  awslogs-group awslogs-region awslogs-stream-prefix awslogs-create-group mode max-buffer-size
            EcsHealthCheck  Command Interval Timeout Retries StartPeriod
            EcsRestartPolicy  Enabled RestartAttemptPeriod
            EcsVolume  Name EFSVolumeConfiguration=EcsEfsVolume
            EcsEfsVolume  FilesystemId TransitEncryption AuthorizationConfig=EcsEfsAuthorization
            EcsEfsAuthorization  AccessPointId IAM

            AWS::EFS::AccessPoint  PosixUser=EfsPosixUser RootDirectory=EfsRootDirectory
            EfsPosixUser  Uid Gid
            EfsRootDirectory  Path CreationInfo=EfsCreationInfo
            EfsCreationInfo  OwnerUid OwnerGid Permissions
            AWS::EFS::FileSystem  BackupPolicy=EfsBackupPolicy FileSystemTags=Tag FileSystemPolicy=*
            EfsBackupPolicy  Status

            AWS::ElasticLoadBalancingV2::Listener  Certificates=ListenerCertificate DefaultActions=ListenerAction
            ListenerCertificate  CertificateArn
            ListenerAction  Type TargetGroupArn RedirectConfig=RedirectConfig FixedResponseConfig=FixedResponseConfig
            RedirectConfig  Protocol Port StatusCode
            FixedResponseConfig  StatusCode ContentType MessageBody
            AWS::ElasticLoadBalancingV2::ListenerRule  Conditions=RuleCondition Actions=ListenerAction
            RuleCondition  Field HostHeaderConfig=RuleValues PathPatternConfig=RuleValues SourceIpConfig=RuleValues
            RuleValues  Values
            AWS::ElasticLoadBalancingV2::LoadBalancer  LoadBalancerAttributes=Tag
            AWS::ElasticLoadBalancingV2::TargetGroup  Matcher=TargetMatcher TargetGroupAttributes=Tag
            TargetMatcher  HttpCode

            AWS::Events::Rule  EventPattern=* Targets=EventTarget
            EventTarget  Id Arn
            AWS::IAM::Policy  PolicyDocument=*
            AWS::IAM::Role  AssumeRolePolicyDocument=* Policies=RolePolicy
            RolePolicy  PolicyName PolicyDocument=*
            AWS::KMS::Key  KeyPolicy=*
            AWS::SNS::TopicPolicy  PolicyDocument=*
            AWS::RDS::DBInstance  MasterUserSecret=RdsMasterSecret Tags=Tag
            RdsMasterSecret  KmsKeyId
            AWS::RDS::DBParameterGroup  Parameters=*
            AWS::SecretsManager::Secret  GenerateSecretString=GenerateSecretString
            GenerateSecretString  SecretStringTemplate GenerateStringKey PasswordLength ExcludePunctuation

            AWS::WAFv2::LoggingConfiguration  RedactedFields=WafFieldToMatch LoggingFilter=WafLoggingFilter
            WafLoggingFilter  DefaultBehavior Filters=WafFilter
            WafFilter  Behavior Requirement Conditions=WafFilterCondition
            WafFilterCondition  ActionCondition=WafActionCondition
            WafActionCondition  Action
            AWS::WAFv2::WebACL  DefaultAction=WafAction VisibilityConfig=WafVisibility Rules=WafRule
            WafRule  Name Priority Action=WafAction VisibilityConfig=WafVisibility Statement=WafStatement
            WafAction  Allow=WafEmpty Block=WafEmpty Count=WafEmpty
            WafEmpty
            WafVisibility  SampledRequestsEnabled CloudWatchMetricsEnabled MetricName
            WafStatement  ByteMatchStatement=WafByteMatch SizeConstraintStatement=WafSizeConstraint RateBasedStatement=WafRateBased IPSetReferenceStatement=WafIpSetReference AndStatement=WafAnd OrStatement=WafOr NotStatement=WafNot
            WafByteMatch  FieldToMatch=WafFieldToMatch PositionalConstraint SearchString TextTransformations=WafTransformation
            WafSizeConstraint  FieldToMatch=WafFieldToMatch ComparisonOperator Size TextTransformations=WafTransformation
            WafFieldToMatch  UriPath=WafEmpty QueryString=WafEmpty SingleHeader=WafSingleHeader
            WafSingleHeader  Name
            WafTransformation  Priority Type
            WafRateBased  AggregateKeyType Limit
            WafIpSetReference  Arn
            WafAnd  Statements=WafStatement
            WafOr  Statements=WafStatement
            WafNot  Statement=WafStatement
            """);

    /** 値が決まっている property（構造または種類 . 名前）と、使ってよい値。 */
    private static final Map<String, Set<String>> VALUES = values("""
            AWS::CloudWatch::Alarm.ComparisonOperator  GreaterThanOrEqualToThreshold LessThanThreshold
            AWS::CloudWatch::Alarm.Statistic  Sum Average Minimum Maximum SampleCount
            AWS::CloudWatch::Alarm.TreatMissingData  breaching notBreaching
            MetricStat.Stat  Minimum
            AWS::ECS::Service.LaunchType  FARGATE
            AWS::ECS::Service.AvailabilityZoneRebalancing  DISABLED
            AWS::ECS::Service.PropagateTags  SERVICE
            EcsAwsvpc.AssignPublicIp  DISABLED
            AWS::ECS::TaskDefinition.NetworkMode  awsvpc
            AWS::ECS::TaskDefinition.RequiresCompatibilities  FARGATE
            EcsPortMapping.Protocol  tcp
            EcsLog.LogDriver  awslogs
            EcsEfsVolume.TransitEncryption  ENABLED
            EcsEfsAuthorization.IAM  ENABLED
            EcsRuntimePlatform.CpuArchitecture  X86_64
            EcsRuntimePlatform.OperatingSystemFamily  LINUX
            EfsBackupPolicy.Status  DISABLED
            AWS::EFS::FileSystem.PerformanceMode  generalPurpose
            AWS::EFS::FileSystem.ThroughputMode  elastic
            ListenerAction.Type  forward redirect fixed-response
            RedirectConfig.StatusCode  HTTP_301
            RuleCondition.Field  host-header path-pattern source-ip
            AWS::ElasticLoadBalancingV2::LoadBalancer.Type  application
            AWS::ElasticLoadBalancingV2::LoadBalancer.IpAddressType  ipv4
            AWS::ElasticLoadBalancingV2::TargetGroup.TargetType  ip
            AWS::ElasticLoadBalancingV2::TargetGroup.Protocol  HTTP
            AWS::ECR::Repository.ImageTagMutability  IMMUTABLE
            EcrEncryption.EncryptionType  AES256
            AWS::WAFv2::WebACL.Scope  REGIONAL
            AWS::WAFv2::IPSet.Scope  REGIONAL
            AWS::WAFv2::IPSet.IPAddressVersion  IPV4
            WafByteMatch.PositionalConstraint  CONTAINS EXACTLY STARTS_WITH
            WafSizeConstraint.ComparisonOperator  GE
            WafTransformation.Type  NONE URL_DECODE NORMALIZE_PATH LOWERCASE
            WafRateBased.AggregateKeyType  IP
            WafLoggingFilter.DefaultBehavior  DROP
            WafFilter.Behavior  KEEP
            WafFilter.Requirement  MEETS_ANY
            WafActionCondition.Action  BLOCK COUNT
            IngressRule.IpProtocol  tcp
            EgressRule.IpProtocol  tcp -1
            AWS::RDS::EventSubscription.SourceType  db-instance
            AWS::SNS::Subscription.Protocol  email
            AWS::Events::Rule.State  ENABLED
            AWS::SSM::Parameter.Type  String
            """);

    private CfnNestedSchema() {
    }

    /** 1 つの resource の property の、内側の誤り（{@code Fn::If} は両方の枝を見る）。 */
    static List<String> problems(String type, Map<String, Object> properties) {
        List<String> problems = new ArrayList<>();
        Map<String, String> nested = STRUCTURES.getOrDefault(type, Map.of());
        properties.forEach((name, value) -> check(type, name, nested.get(name), value, problems));
        return problems;
    }

    /** 使われていない構造（表の消し忘れ）。 */
    static Set<String> unreachable() {
        Set<String> reachable = new TreeSet<>();
        STRUCTURES.keySet().stream().filter(name -> name.startsWith("AWS::")).forEach(name -> reach(name, reachable));
        Set<String> rest = new TreeSet<>(STRUCTURES.keySet());
        rest.removeAll(reachable);
        return rest;
    }

    private static void reach(String name, Set<String> reachable) {
        if (reachable.add(name)) {
            STRUCTURES.get(name).values().stream().filter(target -> target != null && !target.equals("*")).forEach(target -> reach(target, reachable));
        }
    }

    private static void check(String owner, String name, String structure, Object value, List<String> problems) {
        if ("*".equals(structure)) {
            return;
        }
        if (value instanceof List<?> list) {
            list.forEach(each -> check(owner, name, structure, each, problems));
            return;
        }
        if (value instanceof Map) {
            Map<String, Object> map = asMap(value);
            String only = map.size() == 1 ? map.keySet().iterator().next() : "";
            if (only.equals("Fn::If")) {
                check(owner, name, structure, asList(map.get(only)).get(1), problems);
                check(owner, name, structure, asList(map.get(only)).get(2), problems);
            } else if (only.equals("Ref") || only.startsWith("Fn::")) {
                return;
            } else if (structure == null) {
                problems.add(owner + "." + name + " に構造は書けません: " + map.keySet());
            } else {
                Map<String, String> allowed = STRUCTURES.get(structure);
                map.forEach((key, inner) -> {
                    if (!allowed.containsKey(key)) {
                        problems.add(structure + "." + key + " は許可表にありません");
                    } else {
                        check(structure, key, allowed.get(key), inner, problems);
                    }
                });
            }
            return;
        }
        if (structure != null) {
            problems.add(owner + "." + name + " は構造で書きます: " + value);
        }
        Set<String> values = VALUES.get(owner + "." + name);
        if (values != null && !values.contains(String.valueOf(value))) {
            problems.add(owner + "." + name + " に使わない値: " + value);
        }
    }

    private static Map<String, Map<String, String>> parse(String table) {
        Map<String, Map<String, String>> structures = new LinkedHashMap<>();
        table.lines().filter(line -> !line.isBlank()).forEach(line -> {
            String[] words = line.trim().split(" +");
            Map<String, String> names = new LinkedHashMap<>();
            for (int i = 1; i < words.length; i++) {
                int equals = words[i].indexOf('=');
                names.put(equals < 0 ? words[i] : words[i].substring(0, equals), equals < 0 ? null : words[i].substring(equals + 1));
            }
            if (structures.put(words[0], names) != null) {
                throw new IllegalStateException("表の構造が重なっています: " + words[0]);
            }
        });
        structures.values().forEach(names -> names.values().forEach(target -> {
            if (target != null && !target.equals("*") && !structures.containsKey(target)) {
                throw new IllegalStateException("表に無い構造です: " + target);
            }
        }));
        return structures;
    }

    private static Map<String, Set<String>> values(String table) {
        Map<String, Set<String>> values = new LinkedHashMap<>();
        table.lines().filter(line -> !line.isBlank()).forEach(line -> {
            String[] words = line.trim().split(" +");
            values.put(words[0], Set.of(java.util.Arrays.copyOfRange(words, 1, words.length)));
        });
        return values;
    }
}
