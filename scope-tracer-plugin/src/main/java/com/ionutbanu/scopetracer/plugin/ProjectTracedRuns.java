package com.ionutbanu.scopetracer.plugin;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;

/**
 * Releases this project's "Run with Scope Tracer" requests when the project closes (#238). The
 * requests themselves stay in {@link TracedRuns}' static registry, where the Gradle task manager
 * extension finds them by id alone; this service is created when the first request of the project
 * registers and is the parent of each request's message-bus connection, so neither a request nor
 * its subscription outlives the project.
 */
@Service(Service.Level.PROJECT)
final class ProjectTracedRuns implements Disposable {

  private final Project project;

  ProjectTracedRuns(Project project) {
    this.project = project;
  }

  static ProjectTracedRuns getInstance(Project project) {
    return project.getService(ProjectTracedRuns.class);
  }

  @Override
  public void dispose() {
    TracedRuns.projectClosed(project);
  }
}
