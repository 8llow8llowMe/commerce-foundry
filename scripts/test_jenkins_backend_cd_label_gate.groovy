import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.util.regex.Pattern

// Compile only the selected methods. The Pipeline entry point and real GitHub transport are outside this harness.
def methods = [
    'deployLabelPrefix', 'isCommitSha', 'previousSuccessfulCommit', 'isBuildSettingPath',
    'isOwnScopePath', 'isPipelineScopePath', 'classifyAffectedScope', 'parseRepositorySlug',
    'resolveRepositorySlug', 'findMergedPullRequest', 'labelNames', 'resolveDeployLabelContext',
    'resolveMergedDeployLabelContext', 'resolveScopedCommitsSincePreviousSuccess', 'parseScopedCommits',
    'isServiceDeployAllowedByLabels', 'decideDeployByLabels',
]
def lines = new File('Jenkinsfile.backend-common.groovy').readLines('UTF-8')
def source = methods.collect { name ->
    def signature = Pattern.compile('^(?:def|\\w+(?:<[^>]+>)?) ' + name + '\\(')
    int first = lines.findIndexOf { line -> signature.matcher(line).find() }
    assert first >= 0: "Missing gate method ${name}"
    int last = lines[first].endsWith('}') ? first : lines.findIndexOf(first + 1) { line -> line == '}' }
    assert last >= first: "Missing end of gate method ${name}"
    lines[first..last].join('\n')
}.join('\n\n')

def config = [serviceName: 'product-service', fsPath: 'backend/service/product-service']
def context = [branch: 'develop', isPullRequest: 'false', dependencyDirs: ['core/common-core']]
def previous = 'a' * 40
def head = 'b' * 40
def older = 'c' * 40
def docs = 'd' * 40
def other = 'e' * 40
def ownPath = 'backend/service/product-service/build.gradle'
def corePath = 'backend/core/common-core/build.gradle'
def docsPath = 'backend/service/product-service/README.md'
def otherPath = 'backend/service/support-service/build.gradle'
def targetLabel = 'backend-product-service'
def otherLabel = 'backend-support-service'
def slug = 'fixture/shop'
def associated = { sha -> "repos/${slug}/commits/${sha}/pulls".toString() }
def closed = "repos/${slug}/pulls?state=closed&base=develop&sort=updated&direction=desc&per_page=50".toString()
def merged = { int number, List labels ->
    [number: number, merged_at: '2000-01-01T00:00:00Z', base: [ref: 'develop'], labels: labels.collect { [name: it] }]
}
def changeLog = { Map commits -> commits.collect { sha, path -> "@@${sha}\n${path}" }.join('\n') }

def makeGate = { String log, Map responses ->
    def requests = []
    def build = [result: 'SUCCESS', description: null]
    def binding = new Binding([
        env: [GIT_PREVIOUS_SUCCESSFUL_COMMIT: previous],
        currentBuild: build,
        echo: { String ignored -> },
        sh: { Map args ->
            if (args.returnStatus == true && args.script == "git cat-file -e '${previous}^{commit}'") {
                return 0
            }
            assert args.returnStdout == true: 'Only synthetic Git lookups are allowed'
            if (args.script == 'git config --get remote.origin.url || true') {
                return "https://github.com/${slug}.git".toString()
            }
            if (args.script == 'git rev-parse HEAD') {
                return head
            }
            assert args.script == "git -c core.quotePath=false log --first-parent -m --no-renames --format=@@%H --name-only '${previous}..HEAD'"
            return log
        },
        githubApiGet: { String path ->
            requests.add(path)
            assert responses.containsKey(path): "Unexpected synthetic GitHub lookup ${path}"
            def response = responses[path]
            if (response instanceof Exception) {
                throw response
            }
            return JsonOutput.toJson(response)
        },
        readJSON: { Map args -> new JsonSlurper().parseText(args.text) },
    ])
    return [script: new GroovyShell(binding).parse(source, 'BackendLabelGateFixture.groovy'),
            requests: requests, build: build]
}

def labeler = new File('.github/labeler.yml').getText('UTF-8')
def mappingPattern = labeler =~ /(?m)^(backend-[a-z0-9-]+):\r?\n + - changed-files:\r?\n + - any-glob-to-any-file: '([^']+)'\r?$/
def mappings = [:]
while (mappingPattern.find()) {
    mappings[mappingPattern.group(1)] = mappingPattern.group(2)
}
assert mappings[targetLabel] == 'backend/service/product-service/**'
assert mappings[otherLabel] == 'backend/service/support-service/**'
assert mappings['backend-core'] == 'backend/core/**'
assert mappings['backend-docs'] == 'backend/docs/**'
println 'PASS: GitHub label mappings'

def paths = makeGate(changeLog([(docs): docsPath, (other): otherPath]), [:])
assert paths.script.classifyAffectedScope(config.fsPath, config.serviceName, context.dependencyDirs, [docsPath]).scope == 'none'
assert paths.script.classifyAffectedScope(config.fsPath, config.serviceName, context.dependencyDirs, [otherPath]).scope == 'none'
assert paths.script.resolveScopedCommitsSincePreviousSuccess(config, context) == []
def scope = paths.script.classifyAffectedScope(config.fsPath, config.serviceName, context.dependencyDirs,
                                               [docsPath, otherPath, ownPath, corePath])
assert scope.scope == 'own'
assert scope.matched == [ownPath, corePath]
println 'PASS: affected module paths and scoped commit selection'

def labelCases = [
    [[], false], [['backend-core'], false], [['backend-docs'], false],
    [[otherLabel], false], [[targetLabel + '-extra'], false], [[targetLabel], true],
]
labelCases.each { labels, allowed ->
    def unmerged = merged(1, [targetLabel]) + [merged_at: null]
    def wrongBase = merged(2, [targetLabel]) + [base: [ref: 'main']]
    def changedPath = labels == ['backend-core'] ? corePath : ownPath
    def gate = makeGate(changeLog([(head): changedPath]),
                        [(associated(head)): [unmerged, wrongBase, merged(3, labels)]])
    def resolved = gate.script.resolveMergedDeployLabelContext(config, context)
    assert resolved.resolved == 'true'
    assert resolved.labels == labels
    assert gate.script.isServiceDeployAllowedByLabels(config, resolved) == allowed
    assert gate.requests == [associated(head)]
    assert gate.build.result == 'SUCCESS'
}
println 'PASS: exact module label and merged PR filtering'

def batch = makeGate(changeLog([(docs): docsPath, (head): ownPath, (other): otherPath, (older): corePath]), [
    (associated(head)): [],
    (associated(older)): [],
    (closed): [merged(4, [otherLabel]) + [merge_commit_sha: head],
               merged(5, ['backend-core', targetLabel]) + [merge_commit_sha: older]],
])
def combined = batch.script.resolveMergedDeployLabelContext(config, context)
assert combined.labels == [otherLabel, 'backend-core', targetLabel]
assert batch.script.isServiceDeployAllowedByLabels(config, combined)
assert batch.requests == [associated(head), closed, associated(older)]
println 'PASS: labels from scoped commits and one closed PR lookup'

[['', 'NO_PULL_REQUEST'], [changeLog([(head): ownPath]), '']].each { log, reason ->
    def direct = makeGate(log, [(associated(head)): [], (closed): []])
    def noPr = direct.script.resolveMergedDeployLabelContext(config, context)
    assert noPr.resolved == 'true' && noPr.reason == reason && noPr.labels == []
    assert !direct.script.isServiceDeployAllowedByLabels(config, noPr)
    assert direct.requests == [associated(head), closed]
}

def unavailable = makeGate(changeLog([(head): ownPath]),
                           [(associated(head)): new IllegalStateException('synthetic API failure')])
def unresolved = unavailable.script.resolveMergedDeployLabelContext(config, context)
assert unresolved.resolved == 'false' && unresolved.reason == 'API_ERROR'
assert !unavailable.script.isServiceDeployAllowedByLabels(config, unresolved)
assert unavailable.build.result == 'UNSTABLE'
println 'PASS: direct pushes and unavailable GitHub responses'
