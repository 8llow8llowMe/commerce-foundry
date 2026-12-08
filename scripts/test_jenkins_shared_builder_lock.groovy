def loader = new GroovyClassLoader(this.class.classLoader)
loader.parseClass('''
    package com.cloudbees.groovy.cps
    @interface NonCPS {}
''')

def cases = [
    ['Jenkinsfile.backend-common.groovy', "stage('JAR 빌드')", 'withBuilderMemorySlot(config.buildAgentLabel as String)', 'builder-backend'],
    ['Jenkinsfile.frontend-common.groovy', "stage('검사 · 빌드')", 'withBuilderMemorySlot(resolveBuildAgentLabel(config, ctx, shouldDeploy))', 'builder-frontend'],
]

cases.each { fileName, buildStage, buildCall, label ->
    def file = new File(fileName)
    def lines = file.readLines('UTF-8')*.trim()
    int stageIndex = lines.indexOf("${buildStage} {".toString())
    assert stageIndex >= 0
    assert lines[stageIndex + 1] == "${buildCall} {"

    def events = []
    def pipeline = new GroovyShell(loader, new Binding([
        lock: { Map options, Closure work ->
            assert options.resource == 'commerce-foundry-shared-builder-memory'
            events << 'lock'
            try {
                work()
            } finally {
                events << 'unlock'
            }
        },
        node: { String agentLabel, Closure work ->
            events << agentLabel
            work()
        },
    ])).evaluate(file.getText('UTF-8'), fileName.replaceAll(/[^A-Za-z0-9]/, '_') + '.groovy')

    pipeline.withBuilderMemorySlot(label) { events << 'build' }
    assert events == ['lock', label, 'build', 'unlock']

    events.clear()
    pipeline.withBuilderMemorySlot('dedicated-builder') { events << 'build' }
    assert events == ['dedicated-builder', 'build']

    events.clear()
    def failure = new IllegalStateException('synthetic Gradle failure')
    try {
        pipeline.withBuilderMemorySlot(label) { throw failure }
        assert false: 'Expected the build failure to propagate'
    } catch (IllegalStateException caught) {
        assert caught.is(failure)
    }
    assert events == ['lock', label, 'unlock']
}

println '검증 완료 - 백엔드·프론트 공용 빌더 lock, 전용 빌더와 오류 전파'
